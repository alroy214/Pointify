"""Read-only, one-owner source for an eventual complete GitHub creator file list."""
from hashlib import sha256

from firebase_gallery_attribution import UID, is_match, resolve_expert_owner
from firebase_gallery_catalog import ID, Unavailable, timestamp
from firebase_gallery_projection import token
from firebase_gallery_sources import PREFIX, _expert_publication_time, _visible, package_selected_profile
from firestore_server import Timestamp, decode_fields, native_erasure_operation_path
from stage_github_gallery import cursor_caption, preview_png

EXPERT_LIMIT = 24


def _owner_expert_docs(db, tx, owner_key):
    # Exact owner equality (one indexed field), never walk the global feed.
    fields = ("ownerKey", "status", "publishedAt", "publicationVisibility")
    query = {
        "from": [{"collectionId": "expertV2PublicMedia"}],
        "where": {"compositeFilter": {"op": "AND", "filters": [
            {"fieldFilter": {"field": {"fieldPath": "ownerKey"}, "op": "EQUAL",
                             "value": {"stringValue": owner_key}}},
            {"fieldFilter": {"field": {"fieldPath": "status"}, "op": "EQUAL",
                             "value": {"stringValue": "published"}}},
        ]}},
        "select": {"fields": [{"fieldPath": name} for name in fields]},
        "limit": EXPERT_LIMIT + 1,
    }
    rows = db.request("POST", ":runQuery", {"transaction": tx, "structuredQuery": query})
    if type(rows) is not list or not rows or len(rows) > EXPERT_LIMIT + 2:
        raise Unavailable()
    seen = set()
    docs = []
    for i, row in enumerate(rows):
        if type(row) is not dict:
            raise Unavailable()
        if "document" not in row:
            if i != len(rows) - 1 or not (row.get("readTime") or row.get("done") is True):
                raise Unavailable()
            continue
        doc = row["document"]
        name = doc["name"]
        ident = name.rsplit("/", 1)[-1]
        if name != db.path(("expertV2PublicMedia", ident)) or not is_match(ident, ID) or ident in seen:
            raise Unavailable()
        data = decode_fields(doc["fields"])
        if data.get("ownerKey") != owner_key:
            raise Unavailable()
        seen.add(ident)
        docs.append((ident, data, doc.get("createTime")))
    if len(docs) > EXPERT_LIMIT:
        raise Unavailable()  # Do not call a partial catalog the complete set.
    return docs


def _generation(db, tx, uid, expected):
    operations, key = native_erasure_operation_path(uid)
    paths = (("communityAccountErasureAccountGenerations", uid),
             (operations, key), (operations, key.upper()),
             ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper()))
    current, *blocked = db.read(tx, *paths, require_complete=True)
    value = current.fields.get("createdAtMs") if current else None
    if type(value) is not int or value != expected or any(row is not None for row in blocked):
        raise Unavailable()


def _vector_bindings(db, tx, uid):
    query = {
        "from": [{"collectionId": "designs"}],
        "select": {"fields": [{"fieldPath": k} for k in ("ownerUid", "slot", "status", "publishedAt")]},
        "where": {"compositeFilter": {"op": "AND", "filters": [
            {"fieldFilter": {"field": {"fieldPath": "ownerUid"}, "op": "EQUAL",
                             "value": {"stringValue": uid}}},
            {"fieldFilter": {"field": {"fieldPath": "status"}, "op": "EQUAL",
                             "value": {"stringValue": "published"}}},
        ]}},
        "limit": 11,
    }
    result = db.request("POST", ":runQuery", {"transaction": tx, "structuredQuery": query})
    if type(result) is not list or not result or len(result) > 12:
        raise Unavailable()
    seen = set()
    for i, raw in enumerate(result):
        if type(raw) is not dict:
            raise Unavailable()
        if "document" not in raw:
            if i != len(result) - 1 or not (raw.get("readTime") or raw.get("done") is True):
                raise Unavailable()
            continue
        doc = raw["document"]
        data = decode_fields(doc["fields"])
        slot = data.get("slot")
        at = data.get("publishedAt")
        if (slot not in {str(s) for s in range(1, 11)} or slot in seen or data.get("status") != "published"
                or data.get("ownerUid") != uid or type(at) is not Timestamp):
            raise Unavailable()
        ident = uid + "_" + slot
        if doc.get("name") != db.path(("designs", ident)):
            raise Unavailable()
        seen.add(slot)
        yield {"kind": "vector", "sourceId": ident, "publishedAt": at.value}


def _expert_bindings(db, tx, uid, owner_key):
    for ident, data, created in _owner_expert_docs(db, tx, owner_key):
        if data.get("status") != "published":
            continue
        visible = data.get("publicationVisibility", "visible")
        if visible == "hidden":
            continue
        if visible != "visible" or resolve_expert_owner(db, tx, ident, owner_key) != uid:
            raise Unavailable()
        at = _expert_publication_time(data, created)
        yield {"kind": "expert", "sourceId": ident, "ownerUid": uid, "publishedAt": at.value}


def plan_current_creator_files(db, *, reviewed_uid, reviewed_generation):
    """Return opaque GitHub stems only; no writes, profile fields or private ids.

    Call only for a privately reviewed current public creator permit. This is
    not a public reader or a deployable publication path.
    """
    if (db.prefix != PREFIX or not is_match(reviewed_uid, UID)
            or type(reviewed_generation) is not int or reviewed_generation <= 0):
        raise Unavailable()
    owner_key = sha256(reviewed_uid.encode("ascii")).hexdigest()

    def read(tx):
        if not tx:
            raise Unavailable()
        _generation(db, tx, reviewed_uid, reviewed_generation)
        community, gallery = db.read(tx, ("config", "community"), ("config", "communityGallery"),
                                     mask=["enabled", "publicReadEnabled"], require_complete=True)
        if (community is None or gallery is None or community.fields.get("enabled") is not True
                or community.fields.get("publicReadEnabled") is not True or gallery.fields.get("enabled") is not True):
            raise Unavailable()
        if not _visible(db, tx, reviewed_uid, owner_key):
            return [], []
        bindings = list(_vector_bindings(db, tx, reviewed_uid)) + list(_expert_bindings(db, tx, reviewed_uid, owner_key))
        rows = []
        for binding in bindings:
            kind, at = binding["kind"], binding["publishedAt"]
            opaque = token(kind, binding["sourceId"], at)
            profile = package_selected_profile(db, tx, binding)
            preview = preview_png(kind, profile)
            stem = "cursor-" + sha256(opaque.encode("ascii") + sha256(profile).digest()
                                     + sha256(preview).digest()).hexdigest()
            rows.append((timestamp(at), stem, {"kind": kind, "stem": stem, "publishedAt": at,
                                              "caption": cursor_caption(kind, profile)}))
        rows.sort(reverse=True, key=lambda row: row[:2])
        return [row[2] for row in rows], []

    return db.transact(read, read_only=True)
