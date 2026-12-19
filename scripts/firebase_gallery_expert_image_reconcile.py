"""Trusted Preview transaction for paged Expert Images, never a public endpoint."""
from datetime import datetime, timedelta, timezone

from firebase_gallery_attribution import UID, is_match, resolve_expert_owner
from firebase_gallery_catalog import ID, Unavailable, timestamp
from firebase_gallery_expert_asset import checked_expert_asset_record
from firebase_gallery_expert_image_pages import PREVIEW_MAX, plan_expert_images
from firebase_gallery_projection import _same_fields, token
from firebase_gallery_sources import PREFIX
from firestore_server import Timestamp, decode_fields, native_erasure_operation_path

STATE = ("communityGalleryPrivateState", "expertImages")
LEGACY = ("communityGalleryCandidates", "latest")
PAGE_COLLECTION = "communityGalleryImagePages"
MAX_BATCH_BYTES = 6_000_000
MAX_WRITES = 200


def _successful_scan(db, tx):
    # Do not order on publishedAt: Firestore would omit legacy rows with no such field.
    fields = ("publishedAt", "status", "ownerKey", "publicationVisibility", "mime")
    query = {"from": [{"collectionId": "expertV2PublicMedia"}],
             "select": {"fields": [{"fieldPath": key} for key in fields]},
             "where": {"fieldFilter": {"field": {"fieldPath": "status"}, "op": "EQUAL",
                                        "value": {"stringValue": "published"}}},
             "limit": PREVIEW_MAX + 1}
    result = db.request("POST", ":runQuery", {"transaction": tx, "structuredQuery": query})
    if type(result) is not list or not result or len(result) > PREVIEW_MAX + 2:
        raise Unavailable()
    records = {}
    for i, row in enumerate(result):
        if type(row) is not dict:
            raise Unavailable()
        if "document" not in row:
            if i != len(result) - 1 or not (row.get("readTime") or row.get("done") is True):
                raise Unavailable()
            continue
        doc = row["document"]
        ident = doc["name"].rsplit("/", 1)[-1]
        if (not is_match(ident, ID) or ident in records
                or doc["name"] != db.path(("expertV2PublicMedia", ident))):
            raise Unavailable()
        info = decode_fields(doc["fields"])
        if info.get("status") != "published":
            raise Unavailable()
        records[ident] = info
    if len(records) > PREVIEW_MAX:
        raise Unavailable()
    return records


def _owner_state(db, tx, uid, owner_key):
    operations, key = native_erasure_operation_path(uid)
    paths = (("communityAccountErasureAccountGenerations", uid),
             (operations, key), (operations, key.upper()),
             ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper()),
             ("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid),
             ("communityAccountVisibility", owner_key))
    generation, *markers = db.read(tx, *paths, require_complete=True)
    if any(row is not None for row in markers[:4]):
        return None
    labels = ("vector", "owner", "expert")
    if any(row is not None and row.fields.get("state") != "visible" for row in markers[4:]):
        return None
    created = generation.fields.get("createdAtMs") if generation else None
    if type(created) is not int or created <= 0:
        raise Unavailable()
    return created, {label: row is not None for label, row in zip(labels, markers[4:], strict=True)}


def _eligible(db, tx):
    output, owner_states = {}, {}
    total_bytes = 0
    for publication, candidate in _successful_scan(db, tx).items():
        if candidate.get("mime") != "image/png":
            continue  # This is Images, never the separate GIF/Animations feed.
        visibility = candidate.get("publicationVisibility", "visible")
        if visibility == "hidden":
            continue
        owner_key = candidate.get("ownerKey")
        if visibility != "visible" or not is_match(owner_key, ID):
            raise Unavailable()
        uid = resolve_expert_owner(db, tx, publication, owner_key)
        if not is_match(uid, UID):
            raise Unavailable()
        if uid not in owner_states:
            owner_states[uid] = _owner_state(db, tx, uid, owner_key)
        owner_state = owner_states[uid]
        if owner_state is None:
            continue
        generation, markers = owner_state
        at = candidate.get("publishedAt")
        if type(at) is not Timestamp:
            # Public Rules require a real canonical field. Ordinary reconciliation
            # must not perform an unapproved legacy update across user assets.
            raise Unavailable()
        if timestamp(at.value) < timestamp(_time_from_millis(generation)):
            raise Unavailable()
        ident = token("expert", publication, at.value)
        source, = db.read(tx, ("expertV2PublicMedia", publication), require_complete=True,
                          mask=["ownerKey", "status", "publishedAt", "publicationVisibility",
                                "mime", "sha256", "hotspotX", "hotspotY", "payload"])
        if source is None:
            raise Unavailable()
        asset = checked_expert_asset_record(source.fields, {"sourceId": publication,
                                                            "publishedAt": at.value}, owner_key)
        total_bytes += len(asset["payload"])
        if total_bytes > MAX_BATCH_BYTES or ident in output:
            raise Unavailable()
        metadata = {"kind": "expert", "publishedAt": at}
        trusted = {"kind": "expert", "sourceId": publication, "publishedAt": at,
                   "ownerUid": uid, "visibility": markers}
        binding = {"schema": 1, "sourceId": publication, "publishedAt": at, "ownerUid": uid,
                   "generation": generation, "visibility": markers, "guestAssetReadEnabled": True}
        output[ident] = (metadata, trusted, asset, binding)
    return output


def _time_from_millis(value):
    return (datetime(1970, 1, 1, tzinfo=timezone.utc) + timedelta(milliseconds=value)
            ).isoformat().replace("+00:00", "Z")


def _asset_paths(ident):
    return tuple((collection, ident) for collection in (
        "communityGalleryEntries", "communityGalleryBindings",
        "communityGalleryExpertAssets", "communityGalleryExpertAssetBindings"
    ))


def _ids(value, cap):
    if type(value) is not list or len(value) > cap or not all(is_match(item, ID) for item in value):
        raise Unavailable()
    if len(set(value)) != len(value):
        raise Unavailable()
    return value


def _write_change(db, path, old, fields):
    if old is None:
        return db.write(path, fields, exists=False)
    if not _same_fields(old.fields, fields):
        return db.write(path, fields, version=old.version)
    return None


def reconcile_preview_expert_images(db, *, cutoff, apply=False):
    """Recompute after ANY canonical writer; default no live writes or read grants."""
    if db.prefix != PREFIX or type(apply) is not bool:
        raise Unavailable()

    def update(tx):
        if not tx:
            raise Unavailable()
        community, gallery, expert, private, legacy = db.read(
            tx, ("config", "community"), ("config", "communityGallery"), ("config", "expertRecipeQueue"),
            STATE, LEGACY, require_complete=True
        )
        if (not community or not gallery or not expert or community.fields.get("enabled") is not True
                or community.fields.get("publicReadEnabled") is not True
                or gallery.fields.get("enabled") is not True or expert.fields.get("enabled") is not True):
            raise Unavailable()
        if apply and gallery.fields.get("expertImageInventoryWriterEnabled") is not True:
            raise Unavailable()
        old = private.fields if private else {"schema": 1, "assets": [], "pages": []}
        if old.keys() != {"schema", "assets", "pages"} or type(old["schema"]) is not int or old["schema"] != 1:
            raise Unavailable()
        old_assets = set(_ids(old["assets"], PREVIEW_MAX))
        old_pages = set(_ids(old["pages"], PREVIEW_MAX // 25))
        active = _eligible(db, tx)
        paging = plan_expert_images(
            [{"id": ident, "publishedAt": values[0]["publishedAt"].value} for ident, values in active.items()],
            cutoff=cutoff, complete=True, ready_ids=frozenset(active),
        )
        asset_paths = {path for ident in old_assets | active.keys() for path in _asset_paths(ident)}
        page_paths = {(PAGE_COLLECTION, ident) for ident in old_pages | paging.keys()}
        seen_legacy = legacy.fields if legacy else {"schema": 1, "ids": []}
        if seen_legacy.keys() != {"schema", "ids"} or type(seen_legacy["schema"]) is not int or seen_legacy["schema"] != 1:
            raise Unavailable()
        legacy_ids = _ids(seen_legacy["ids"], 24)
        paths = sorted(asset_paths | page_paths | {("communityGalleryEntries", ident) for ident in legacy_ids})
        docs = dict(zip(paths, db.read(tx, *paths, require_complete=True), strict=True))
        current = [(timestamp(val[0]["publishedAt"].value), ident) for ident, val in active.items()]
        # Preserve and order existing Vector rows on the shared legacy surface,
        # without granting Vector bytes or overwriting their projection.
        for ident in legacy_ids:
            entry = docs[("communityGalleryEntries", ident)]
            if entry and entry.fields.get("kind") == "vector":
                at = entry.fields.get("publishedAt")
                if type(at) is not Timestamp:
                    raise Unavailable()
                current.append((timestamp(at.value), ident))
        current.sort(reverse=True)
        desired = {path: row for ident, values in active.items()
                   for path, row in zip(_asset_paths(ident), values, strict=True)}
        desired.update({(PAGE_COLLECTION, ident): fields for ident, fields in paging.items()})
        desired[LEGACY] = {"schema": 1, "ids": [ident for _, ident in current[:24]]}
        desired[STATE] = {"schema": 1, "assets": sorted(active), "pages": sorted(set(paging) - {"latest"})}
        docs.update({LEGACY: legacy, STATE: private})
        owned = {path for ident in old_assets for path in _asset_paths(ident)} | {
            (PAGE_COLLECTION, ident) for ident in old_pages
        }
        for path in desired.keys() - owned - {STATE, LEGACY, (PAGE_COLLECTION, "latest")}:
            # Initial exact adoption is permitted, never blind replacement of a
            # pre-existing node belonging to another projection.
            row = docs[path]
            if row is not None and not _same_fields(row.fields, desired[path]):
                raise Unavailable()
        writes = [write for path, fields in desired.items()
                  if (write := _write_change(db, path, docs[path], fields)) is not None]
        for path in sorted(owned - desired.keys()):
            row = docs[path]
            if row is not None:
                writes.append({"delete": db.path(path), "currentDocument": {"updateTime": row.version}})
        if len(writes) > MAX_WRITES:
            raise Unavailable()
        return ({"candidates": len(active), "pages": len(paging), "wouldWrite": len(writes), "applied": apply},
                writes if apply else [])

    return db.transact(update, read_only=not apply)
