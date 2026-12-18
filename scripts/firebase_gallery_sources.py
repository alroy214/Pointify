"""Bounded same-transaction Firestore source reader for direct Preview gallery."""
from hashlib import sha256

from firebase_gallery_attribution import UID, is_match, resolve_expert_owner
from firebase_gallery_catalog import ID, Unavailable, timestamp
from firebase_gallery_projection import LIMIT, VECTOR_ID
from firestore_server import Timestamp, decode_fields
from firebase_gallery_vector import Unavailable as InvalidVector, vector_profile

PREFIX = "projects/pointify-community-preview/databases/(default)/documents"
CAP = 48


def native_erasure_operation_path(uid):
    if not is_match(uid, UID):
        raise Unavailable()
    key = sha256(("pointify-preview-erasure:" + uid).encode("ascii")).hexdigest()
    return "communityAccountErasureOperations", key


class SourceUnavailable(Unavailable):
    """A fixed local category, without a document or upstream error name."""


def _listed(db, tx, collection, mask, id_pattern):
    query = {"from": [{"collectionId": collection}],
             "select": {"fields": [{"fieldPath": k} for k in mask]},
             "where": {"fieldFilter": {"field": {"fieldPath": "status"}, "op": "EQUAL",
                                        "value": {"stringValue": "published"}}},
             "orderBy": [{"field": {"fieldPath": k}, "direction": "DESCENDING"}
                         for k in ("publishedAt", "__name__")], "limit": CAP + 1}
    rows = db.request("POST", ":runQuery", {"transaction": tx, "structuredQuery": query})
    if type(rows) is not list or not rows or len(rows) > CAP + 2:
        raise Unavailable()
    prior = None
    records = []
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
        if not is_match(ident, id_pattern) or name != db.path((collection, ident)):
            raise Unavailable()
        data = decode_fields(doc["fields"])
        moment = data.get("publishedAt")
        if data.get("status") != "published" or not isinstance(moment, Timestamp):
            raise Unavailable()
        current = timestamp(moment.value), name
        if prior is not None and current >= prior:
            raise Unavailable()
        prior = current
        records.append((ident, moment.value, data))
    if len(records) > CAP:
        raise Unavailable()
    return records


def _visible(db, tx, uid, owner_key=None):
    collection, key = native_erasure_operation_path(uid)
    paths = [(collection, key), (collection, key.upper()),
             ("communityVectorAccountVisibility", uid),
             ("communityVectorOwnerVisibility", uid)]
    if owner_key is not None:
        paths.append(("communityAccountVisibility", owner_key))
    names = [db.path(path) for path in paths]
    result = db.request("POST", ":batchGet", {"documents": names, "transaction": tx,
                                             "mask": {"fieldPaths": ["state"]}})
    if type(result) is not list or len(result) != len(names):
        raise Unavailable()
    seen = set()
    allowed = True
    for raw in result:
        found = raw.get("found")
        absent = raw.get("missing")
        if (found is None) == (absent is None):
            raise Unavailable()
        name = absent if found is None else found["name"]
        if name not in names or name in seen or not raw.get("readTime"):
            raise Unavailable()
        seen.add(name)
        if found is not None:
            allowed &= (name not in names[:2]
                        and decode_fields(found.get("fields", {})).get("state") == "visible")
    return allowed


def read_verified_sources(db, tx):
    """Return planner inputs or raise instead of replacing a valid prior projection."""
    if db.prefix != PREFIX or not tx:
        raise Unavailable()
    vector, expert = [], []
    phase = "vector_query"
    try:
        vector_fields = ("status", "ownerUid", "publishedAt", "hasImage", "version", "pointer")
        for ident, moment, data in _listed(db, tx, "designs", vector_fields, VECTOR_ID):
            phase = "vector_visibility"
            uid = data.get("ownerUid")
            if not is_match(uid, UID) or ident.rsplit("_", 1)[0] != uid or not _visible(db, tx, uid):
                continue
            try:
                vector_profile(data, owner_visible=True)
            except InvalidVector:
                continue
            vector.append({"sourceId": ident, "publishedAt": moment})
        phase = "expert_query"
        expert_fields = ("status", "ownerKey", "publishedAt", "mime", "hotspotX", "hotspotY")
        for ident, moment, data in _listed(db, tx, "expertV2PublicMedia", expert_fields, ID):
            if data.get("mime") != "image/png" or not all(
                    type(data.get(k)) in (int, float) and 0 <= data[k] <= 0.99
                    for k in ("hotspotX", "hotspotY")):
                continue
            phase = "expert_attribution"
            key = data.get("ownerKey")
            uid = resolve_expert_owner(db, tx, ident, key) if is_match(key, ID) else None
            phase = "expert_visibility"
            if uid is not None and _visible(db, tx, uid, key):
                expert.append({"sourceId": ident, "publishedAt": moment, "ownerUid": uid})
    except (Unavailable, KeyError, TypeError, ValueError, AttributeError):
        raise SourceUnavailable(phase) from None
    if max(len(vector), len(expert)) > LIMIT:
        raise SourceUnavailable("candidate_limit")
    return vector, expert, True, True


def prove_selected_profile(db, tx, binding):
    """Called only with a winning binding from read_verified_sources in this transaction.

    Return no media: package only the selected row, verify it, then discard bytes.
    """
    package_selected_profile(db, tx, binding)


def package_selected_profile(db, tx, binding):
    """Return a validated package only to the approved guest transport."""
    from firebase_gallery_artifacts import profile_artifact
    if db.prefix != PREFIX or not tx:
        raise Unavailable()
    kind, ident = binding["kind"], binding["sourceId"]
    if kind == "vector" and is_match(ident, VECTOR_ID):
        uid = ident.rsplit("_", 1)[0]
        collection = "designs"
        owner_field, owner_value = "ownerUid", uid
        fields = ["hasImage", "version", "pointer"]
        visibility_key = None
    elif kind == "expert" and is_match(ident, ID) and is_match(binding.get("ownerUid"), UID):
        uid = binding["ownerUid"]
        collection = "expertV2PublicMedia"
        visibility_key = sha256(uid.encode("ascii")).hexdigest()
        owner_field, owner_value = "ownerKey", visibility_key
        fields = ["mime", "sha256", "hotspotX", "hotspotY", "payload"]
    else:
        raise Unavailable()
    if not _visible(db, tx, uid, visibility_key):
        raise Unavailable()
    row, = db.read(tx, (collection, ident), mask=["status", "publishedAt", owner_field, *fields])
    if (row is None or row.fields.get(owner_field) != owner_value
            or row.fields.get("publishedAt") != Timestamp(binding["publishedAt"])):
        raise Unavailable()
    return profile_artifact(kind, row.fields, owner_visible=True)
