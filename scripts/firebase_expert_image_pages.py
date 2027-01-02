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


def prepare_page_transition(db, tx, old_ids, new_ids):
    """CAS active pages and remove obsolete content using update-only paired tombstones."""
    if type(tx) is not str or not tx:
        raise Unavailable()
    old_revision, old_pages = plan_pages(old_ids)
    new_revision, new_pages = plan_pages(new_ids)
    tomb = {"schema": 1, "state": "retired"}
    writes = []
    for key in sorted(set(old_pages) | set(new_pages)):
        old_page, old_receipt = _complete(db, tx, (PAGES, key), (RECEIPTS, key))
        if key in old_pages:
            if (old_page is None or old_receipt is None or old_page.fields != old_pages[key]
                    or old_receipt.fields != {"revision": old_revision, "page": old_pages[key]}):
                raise Unavailable()
        elif old_page is not None or old_receipt is not None:
            if (old_page is None or old_receipt is None or old_page.fields != tomb
                    or old_receipt.fields != tomb or old_page.version != old_receipt.version):
                raise Unavailable()
        if key in new_pages:
            page = new_pages[key]
            receipt = {"revision": new_revision, "page": page}
        else:
            page = receipt = tomb
        for collection, row, value in ((PAGES, old_page, page), (RECEIPTS, old_receipt, receipt)):
            if row is None or row.fields != value:
                writes.append(db.write((collection, key), value, exists=False if row is None else None,
                                       version=row.version if row is not None else None))
    return new_revision, writes


def prepare_legacy_single_page_normalization(db, tx, *, expected_revision, expected_ids, enabled=False):
    """One reviewed single-root legacy revision normalization; no asset or identity edits."""
    if (enabled is not True or type(tx) is not str or not tx
            or db.prefix != PREFIX or not _hex(ID, expected_revision)
            or type(expected_ids) is not list or len(expected_ids) != 3):
        raise Unavailable()
    new_revision, new_pages = plan_pages(expected_ids)
    if new_revision == expected_revision or set(new_pages) != {"latest"}:
        raise Unavailable()
    config, page, receipt = _complete(db, tx, CURRENT, (PAGES, "latest"), (RECEIPTS, "latest"))
    expected_page = new_pages["latest"]
    if (_fields(config).get("enabled") is not True
            or _fields(config).get("expertImagePageRevision") != expected_revision
            or _fields(page) != expected_page
            or _fields(receipt) != {"revision": expected_revision, "page": expected_page}):
        raise Unavailable()
    for collection in (PAGES, RECEIPTS):
        rows = db.request("POST", ":runQuery", {"transaction": tx, "structuredQuery": {
            "from": [{"collectionId": collection}], "select": {"fields": [{"fieldPath": "__name__"}]},
            "limit": 2}})
        if (type(rows) is not list or len(rows) != 1 or type(rows[0]) is not dict
                or not rows[0].get("readTime") or type(rows[0].get("document")) is not dict
                or rows[0]["document"].get("name") != db.path((collection, "latest"))):
            raise Unavailable()
    change = db.write(CURRENT, {"expertImagePageRevision": new_revision}, version=config.version)
    change["updateMask"] = {"fieldPaths": ["expertImagePageRevision"]}
    return new_revision, [db.write((PAGES, "latest"), expected_page, version=page.version),
        db.write((RECEIPTS, "latest"), {"revision": new_revision, "page": expected_page}, version=receipt.version), change]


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
    """Read-only legacy plan; only the exact native postcommit producer may write."""
    if (db.prefix != PREFIX or not _hex(ID, source_id) or not _hex(ID, expected_sha)
            or type(apply) is not bool):
        raise Unavailable()

    if apply:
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
        return result, []

    return db.transact(prepare, read_only=not apply)
