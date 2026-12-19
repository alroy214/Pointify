"""Bounded same-transaction Firestore source reader for direct Preview gallery."""
from hashlib import sha256

from firebase_gallery_attribution import UID, is_match, resolve_expert_owner
from firebase_gallery_catalog import ID, Unavailable, timestamp
from firebase_gallery_projection import LIMIT, VECTOR_ID
from firestore_server import Timestamp, decode_fields, native_erasure_operation_path
from firebase_gallery_vector import Unavailable as InvalidVector, vector_profile

PREFIX = "projects/pointify-community-preview/databases/(default)/documents"
CAP = 48


def _expert_publication_time(data, created):
    # The trusted Expert gateway creates public media only at confirmation
    # (exists:false) and binds it to the published job. Never use updateTime.
    # See Firestore REST Document.createTime; only use the fallback after
    # read_verified_sources has proved the exact trusted job and review.
    moment = data.get("publishedAt") if "publishedAt" in data else Timestamp(created)
    if not isinstance(moment, Timestamp):
        raise Unavailable()
    timestamp(moment.value)
    return moment


def _listed(db, tx, collection, mask, id_pattern, *, expert=False):
    order = ("__name__",) if expert else ("publishedAt", "__name__")
    query = {"from": [{"collectionId": collection}],
             "select": {"fields": [{"fieldPath": k} for k in mask]},
             "where": {"fieldFilter": {"field": {"fieldPath": "status"}, "op": "EQUAL",
                                        "value": {"stringValue": "published"}}},
             "orderBy": [{"field": {"fieldPath": k}, "direction": "DESCENDING"}
                         for k in order], "limit": CAP + 1}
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
        moment = _expert_publication_time(data, doc.get("createTime")) if expert else data.get("publishedAt")
        if data.get("status") != "published" or not isinstance(moment, Timestamp):
            raise Unavailable()
        current = name if expert else (timestamp(moment.value), name)
        if prior is not None and current >= prior:
            raise Unavailable()
        prior = current
        records.append((ident, moment.value, data))
    if len(records) > CAP:
        raise Unavailable()
    return records


def _visibility(db, tx, uid, owner_key=None):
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
    presence = {}
    labels = dict(zip(names[2:], ("vector", "owner", "expert")))
    for raw in result:
        found = raw.get("found")
        absent = raw.get("missing")
        if (found is None) == (absent is None):
            raise Unavailable()
        name = absent if found is None else found["name"]
        if name not in names or name in seen or not raw.get("readTime"):
            raise Unavailable()
        seen.add(name)
        if name in labels:
            presence[labels[name]] = found is not None
        if found is not None:
            allowed &= (name not in names[:2]
                        and decode_fields(found.get("fields", {})).get("state") == "visible")
    return allowed, presence


def _visible(db, tx, uid, owner_key=None):
    return _visibility(db, tx, uid, owner_key)[0]


def read_verified_sources(db, tx, *, include_presence=False):
    """Return planner inputs or raise instead of replacing a valid prior projection."""
    if db.prefix != PREFIX or not tx:
        raise Unavailable()
    vector, expert = [], []
    try:
        vector_fields = ("status", "ownerUid", "publishedAt", "hasImage", "version", "pointer")
        for ident, moment, data in _listed(db, tx, "designs", vector_fields, VECTOR_ID):
            uid = data.get("ownerUid")
            if not is_match(uid, UID) or ident.rsplit("_", 1)[0] != uid:
                continue
            allowed, presence = _visibility(db, tx, uid)
            if not allowed:
                continue
            try:
                vector_profile(data, owner_visible=True)
            except InvalidVector:
                continue
            row = {"sourceId": ident, "publishedAt": moment}
            if include_presence:
                row["visibility"] = presence
            vector.append(row)
        expert_fields = (
            "status", "ownerKey", "publishedAt", "mime", "hotspotX", "hotspotY", "publicationVisibility",
        )
        for ident, moment, data in _listed(db, tx, "expertV2PublicMedia", expert_fields, ID, expert=True):
            if data.get("publicationVisibility", "visible") != "visible":
                continue
            if data.get("mime") != "image/png" or not all(
                    type(data.get(k)) in (int, float) and 0 <= data[k] <= 0.99
                    for k in ("hotspotX", "hotspotY")):
                continue
            key = data.get("ownerKey")
            uid = resolve_expert_owner(db, tx, ident, key) if is_match(key, ID) else None
            if uid is not None:
                allowed, presence = _visibility(db, tx, uid, key)
                if allowed:
                    row = {"sourceId": ident, "publishedAt": moment, "ownerUid": uid}
                    if include_presence:
                        row["visibility"] = presence
                    expert.append(row)
    except (KeyError, TypeError, ValueError, AttributeError):
        raise Unavailable() from None
    if max(len(vector), len(expert)) > LIMIT:
        raise Unavailable()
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
        fields = ["mime", "sha256", "hotspotX", "hotspotY", "payload", "publicationVisibility"]
    else:
        raise Unavailable()
    if not _visible(db, tx, uid, visibility_key):
        raise Unavailable()
    mask = ["status", "publishedAt", owner_field, *fields]
    if kind == "expert":
        # BatchGet retains createTime even when document fields are masked.
        # Match the exact path and timestamp again before serializing pixels.
        name = db.path((collection, ident))
        rows = db.request("POST", ":batchGet", {"documents": [name], "transaction": tx,
                                               "mask": {"fieldPaths": mask}})
        found = rows[0].get("found") if isinstance(rows, list) and len(rows) == 1 and isinstance(rows[0], dict) else None
        if not isinstance(found, dict) or found.get("name") != name or not rows[0].get("readTime"):
            raise Unavailable()
        data = decode_fields(found.get("fields", {}))
        if data.get("status") != "published" or data.get("publicationVisibility", "visible") != "visible":
            raise Unavailable()
        moment = _expert_publication_time(data, found.get("createTime"))
    else:
        row, = db.read(tx, (collection, ident), mask=mask)
        if row is None:
            raise Unavailable()
        data, moment = row.fields, row.fields.get("publishedAt")
    if (data.get(owner_field) != owner_value or not isinstance(moment, Timestamp)
            or timestamp(moment.value) != timestamp(binding["publishedAt"])):
        raise Unavailable()
    return profile_artifact(kind, data, owner_visible=True)
