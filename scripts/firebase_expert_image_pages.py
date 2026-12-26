"""Preview-only Expert Images transaction; defaults to a local dry-run."""
from datetime import datetime, timezone
from hashlib import sha256
import re
from unicodedata import category, normalize

from firebase_gallery_attribution import UID, resolve_expert_owner
from firebase_gallery_catalog import ID, Unavailable, timestamp
from firebase_gallery_projection import token
from firestore_server import Timestamp, native_erasure_operation_path

PREFIX = "projects/pointify-community-preview/databases/(default)/documents"
CURRENT = ("config", "communityGallery")
PAGES = "communityGalleryImagePages"
RECEIPTS = "communityGalleryImagePageReceipts"
ASSETS = "communityGalleryExpertAssets"
BINDINGS = "communityGalleryExpertAssetBindings"
PAGE_SIZE = 25
MAX_PAGES = 10
PNG = b"\x89PNG\r\n\x1a\n"
PAGE_KEY = re.compile(r"[a-f0-9]{32,64}")


def _hex(pattern, value):
    return type(value) is str and pattern.fullmatch(value) is not None


def _complete(db, tx, *paths):
    rows = db.read(tx, *paths, require_complete=True)
    if len(rows) != len(paths):
        raise Unavailable()
    return rows


def _fields(row):
    if row is None or type(row.fields) is not dict:
        raise Unavailable()
    return row.fields


def _ordered_pages(db, tx, revision):
    seen, ids, cursor = set(), [], "latest"
    for _ in range(MAX_PAGES):
        if cursor in seen:
            raise Unavailable()
        seen.add(cursor)
        row, receipt = _complete(db, tx, (PAGES, cursor), (RECEIPTS, cursor))
        data = _fields(row)
        if (set(data) != {"schema", "ids", "next"} or type(data["schema"]) is not int
                or data["schema"] != 1 or _fields(receipt) != {"revision": revision, "page": data}):
            raise Unavailable()
        batch, next_page = data["ids"], data["next"]
        if (type(batch) is not list or len(batch) > PAGE_SIZE
                or not all(_hex(ID, ident) for ident in batch)
                or len(set(batch)) != len(batch) or set(batch).intersection(ids)):
            raise Unavailable()
        ids.extend(batch)
        if next_page is None:
            return ids
        if len(batch) != PAGE_SIZE or not _hex(PAGE_KEY, next_page):
            raise Unavailable()
        cursor = next_page
    raise Unavailable()


def plan_pages(ids):
    """Deterministic, revision-scoped cursor keys with one exact receipt per page."""
    if (type(ids) is not list or len(ids) > PAGE_SIZE * MAX_PAGES
            or not all(_hex(ID, ident) for ident in ids) or len(set(ids)) != len(ids)):
        raise Unavailable()
    revision = sha256(("pointify-expert-images-pages-v1\n" + "\n".join(ids)).encode("ascii")).hexdigest()
    chunks = [ids[i:i + PAGE_SIZE] for i in range(0, len(ids), PAGE_SIZE)] or [[]]
    keys = ["latest", *(sha256(f"{revision}\n{i}".encode("ascii")).hexdigest()[:32]
                        for i in range(1, len(chunks)))]
    pages = {key: {"schema": 1, "ids": chunk, "next": keys[i + 1] if i + 1 < len(keys) else None}
             for i, (key, chunk) in enumerate(zip(keys, chunks, strict=True))}
    return revision, pages


def _owner_visibility(db, tx, uid, owner_key, published_at):
    operation, key = native_erasure_operation_path(uid)
    generation, lower, upper, fence_lower, fence_upper, *markers = _complete(
        db, tx, ("communityAccountErasureAccountGenerations", uid),
        (operation, key), (operation, key.upper()),
        ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper()),
        ("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid),
        ("communityAccountVisibility", owner_key),
    )
    current = _fields(generation).get("createdAtMs")
    if (type(current) is not int or current <= 0 or any(
            item is not None for item in (lower, upper, fence_lower, fence_upper))):
        raise Unavailable()
    seconds, fraction = timestamp(published_at.value)
    published_ms = int(datetime.strptime(seconds, "%Y-%m-%dT%H:%M:%S").replace(
        tzinfo=timezone.utc).timestamp()) * 1000 + int(fraction[:3])
    if current > published_ms or any(item is not None and _fields(item).get("state") != "visible"
                                     for item in markers):
        raise Unavailable()
    return current, dict(zip(("vector", "owner", "expert"), (item is not None for item in markers), strict=True))


def _public_credit(s, source_id, expected_sha, generation):
    value = s.get("publicArtworkTitle")
    creator = s.get("publicCreatorHandle")
    if (type(value) is not str or not 1 <= len(value) <= 60 or value != value.strip()
            or normalize("NFC", value) != value or any(category(char).startswith("C") for char in value)
            or type(creator) is not str or re.fullmatch(r"@[a-z]{3,12}_[a-z]{3,12}_[0-9]{4}", creator) is None
            or type(s.get("publicCreditGeneration")) is not int or s["publicCreditGeneration"] != generation):
        return None
    return {"schema": 1, "publicationId": source_id, "sha256": expected_sha,
            "title": value, "creator": creator}


def _proven_asset(db, tx, source_id, expected_sha):
    source, = _complete(db, tx, ("expertV2PublicMedia", source_id))
    s = _fields(source)
    image, published_at, owner = s.get("payload"), s.get("publishedAt"), s.get("ownerKey")
    if (s.get("status") != "published" or s.get("publicationVisibility", "visible") != "visible"
            or s.get("mime") != "image/png" or not _hex(ID, owner)
            or not isinstance(published_at, Timestamp)
            or s.get("sha256") != expected_sha or type(image) is not bytes
            or not len(PNG) <= len(image) <= 262_144 or not image.startswith(PNG)
            or sha256(image).hexdigest() != expected_sha
            or any(type(s.get(k)) not in (int, float) or not 0 <= s[k] <= 0.99
                   for k in ("hotspotX", "hotspotY"))):
        raise Unavailable()
    uid = resolve_expert_owner(db, tx, source_id, owner, require_complete=True)
    if not _hex(UID, uid):
        raise Unavailable()
    generation, visibility = _owner_visibility(db, tx, uid, owner, published_at)
    opaque = token("expert", source_id, published_at.value)
    asset = {"schema": 1, "publicationId": source_id, **{key: s[key] for key in
             ("mime", "sha256", "hotspotX", "hotspotY", "payload")}}
    binding = {"schema": 1, "ownerUid": uid, "generation": generation, "sourceId": source_id,
               "publishedAt": published_at, "visibility": visibility, "guestAssetReadEnabled": True}
    return opaque, asset, binding, _public_credit(s, source_id, expected_sha, generation)


def add_verified_expert_png(db, source_id, expected_sha, *, apply=False):
    """Add only a verified new event, without copying/migrating historical artwork."""
    if (db.prefix != PREFIX or not _hex(ID, source_id) or not _hex(ID, expected_sha)
            or type(apply) is not bool):
        raise Unavailable()

    def prepare(tx):
        config, = _complete(db, tx, CURRENT)
        fields = _fields(config)
        revision = fields.get("expertImagePageRevision")
        if fields.get("enabled") is not True or not _hex(ID, revision):
            raise Unavailable()
        ids = _ordered_pages(db, tx, revision)
        opaque, asset, binding, credit = _proven_asset(db, tx, source_id, expected_sha)
        old_asset, old_binding = _complete(db, tx, (ASSETS, opaque), (BINDINGS, opaque))
        if opaque in ids:
            if _fields(old_asset) != asset or _fields(old_binding) != binding:
                raise Unavailable()
            return {"changed": False, "count": len(ids)}, []
        if old_asset is not None or old_binding is not None:
            raise Unavailable()
        if ids:
            latest, = _complete(db, tx, (BINDINGS, ids[0]))
            latest_time = _fields(latest).get("publishedAt")
            if (not isinstance(latest_time, Timestamp)
                    or timestamp(binding["publishedAt"].value) <= timestamp(latest_time.value)):
                raise Unavailable()  # Never silently reorder a partial/out-of-order source.
        new_revision, pages = plan_pages([opaque, *ids])
        result = {"changed": True, "count": len(ids) + 1}
        if not apply:
            return result, []
        writes = [db.write((ASSETS, opaque), asset, exists=False), db.write((BINDINGS, opaque), binding, exists=False)]
        if credit is not None:
            writes.append(db.write(("communityGalleryExpertCredits", opaque), credit, exists=False))
        for key, page in pages.items():
            writes.extend((db.write((PAGES, key), page),
                           db.write((RECEIPTS, key), {"revision": new_revision, "page": page})))
        # Preserve every unrelated setting, and never activate a disabled gallery.
        config_write = db.write(CURRENT, {"expertImagePageRevision": new_revision}, version=config.version)
        config_write["updateMask"] = {"fieldPaths": ["expertImagePageRevision"]}
        return result, [*writes, config_write]

    return db.transact(prepare, read_only=not apply)


def plan_replace_verified_expert_image(db, tx, *, uid, binding, old_public, new_public):
    """Exact same-format revision projection; never adds membership or creates an asset.

    Only called by the authenticated owner CAS in its transaction. Page revision is
    defined solely by ordered opaque membership, so it and every receipt remain
    unchanged. A format transition needs a separate membership policy.
    """
    if db.prefix != PREFIX or old_public.get("mime") != new_public.get("mime"):
        raise Unavailable()
    owner, _ = binding.validate(uid)
    source_id = binding.publication
    stamp = old_public.get("publishedAt")
    image_fields = ("mime", "sha256", "hotspotX", "hotspotY", "payload")
    if (not isinstance(stamp, Timestamp) or old_public.get("ownerKey") != owner
            or old_public.get("status") != "published"
            or old_public.get("publicationVisibility", "visible") not in ("visible", "hidden")
            or old_public.get("sha256") != binding.prior_sha256
            or {k: v for k, v in old_public.items() if k not in image_fields}
               != {k: v for k, v in new_public.items() if k not in image_fields}):
        raise Unavailable()
    source, config = _complete(db, tx, ("expertV2PublicMedia", source_id), CURRENT)
    if _fields(source) != old_public:
        raise Unavailable()
    fields = _fields(config)
    revision = fields.get("expertImagePageRevision")
    if fields.get("enabled") is not True or not _hex(ID, revision):
        raise Unavailable()
    ids = _ordered_pages(db, tx, revision)
    opaque = token("expert", source_id, stamp.value)
    asset_path, binding_path, credit_path = ((ASSETS, opaque), (BINDINGS, opaque),
                                              ("communityGalleryExpertCredits", opaque))
    asset, asset_binding, credit = _complete(db, tx, asset_path, binding_path, credit_path)
    if opaque not in ids:
        if any(row is not None for row in (asset, asset_binding, credit)):
            raise Unavailable()  # Never amend an orphan or add missing membership here.
        return []
    if old_public.get("mime") != "image/png":
        raise Unavailable()
    # Exact owner and generation proof, including the existing erasure and visibility gates.
    if resolve_expert_owner(db, tx, source_id, owner, require_complete=True) != uid:
        raise Unavailable()
    generation, owner_visibility = _owner_visibility(db, tx, uid, owner, stamp)
    if generation != binding.owner_generation:
        raise Unavailable()
    expected_binding = {"schema": 1, "ownerUid": uid, "generation": generation,
                        "sourceId": source_id, "publishedAt": stamp,
                        "visibility": owner_visibility, "guestAssetReadEnabled": True}
    if _fields(asset_binding) != expected_binding:
        raise Unavailable()
    expected_asset = {"schema": 1, "publicationId": source_id,
                      **{key: old_public[key] for key in image_fields}}
    if _fields(asset) != expected_asset:
        raise Unavailable()
    for canonical in (old_public, new_public):
        payload, digest = canonical.get("payload"), canonical.get("sha256")
        if (not _hex(ID, digest) or type(payload) is not bytes
                or not len(PNG) <= len(payload) <= 262_144 or not payload.startswith(PNG)
                or sha256(payload).hexdigest() != digest
                or any(type(canonical.get(k)) not in (int, float) or not 0 <= canonical[k] <= 0.99
                       for k in ("hotspotX", "hotspotY"))):
            raise Unavailable()
    def masked(path, row, patch):
        if type(row.version) is not str or not row.version:
            raise Unavailable()
        write = db.write(path, patch, version=row.version)
        write["updateMask"] = {"fieldPaths": sorted(patch)}
        return write
    changed = {k: new_public[k] for k in image_fields if new_public[k] != old_public[k]}
    writes = [masked(asset_path, asset, changed)] if changed else []
    if credit is not None:
        expected_credit = _public_credit(old_public, source_id, old_public["sha256"], generation)
        if expected_credit is None or _fields(credit) != expected_credit:
            raise Unavailable()
        if new_public["sha256"] != old_public["sha256"]:
            writes.append(masked(credit_path, credit, {"sha256": new_public["sha256"]}))
    # Do not modify binding, visibility, membership, receipts, config, or creator fields.
    return writes
