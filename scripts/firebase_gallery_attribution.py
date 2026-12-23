"""Private attribution for Pointify's Firebase gallery projection, no public data."""
import re
from hashlib import sha256

from firebase_gallery_catalog import Unavailable
from firestore_server import decode_fields

DIGEST = re.compile(r"[a-f0-9]{64}")
UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
JOB_ID = re.compile(r"[A-Za-z0-9_-]{1,128}")
COLLECTION = "expertV2TrustedJobs"
NO_TRUSTED_JOB = object()


def is_match(value, pattern):
    return type(value) is str and pattern.fullmatch(value) is not None


def resolve_expert_owner(db, tx, publication, owner_key, *, require_complete=False, distinguish_absent=False,
                         note=lambda *_: None):
    """Join against precisely one authoritative job and its private review.

    No lookup against the users collection and no reversal of owner hashes.
    Returns None for rows without trusted attribution. Malformed/ambiguous query
    observations abort the snapshot rather than being treated as empty.
    """
    if not tx or not is_match(publication, DIGEST) or not is_match(owner_key, DIGEST):
        raise Unavailable()
    query = {
        "from": [{"collectionId": COLLECTION}],
        "select": {"fields": [{"fieldPath": k} for k in ("status", "owner", "publicationId")]},
        "where": {"fieldFilter": {"field": {"fieldPath": "publicationId"},
                                  "op": "EQUAL", "value": {"stringValue": publication}}},
        "limit": 2,
    }
    note("expert-attribution-query")
    rows = db.request("POST", ":runQuery", {"transaction": tx, "structuredQuery": query})
    if type(rows) is not list or not rows or len(rows) > 3:
        raise Unavailable()
    documents = []
    for i, row in enumerate(rows):
        if type(row) is not dict:
            raise Unavailable()
        if "document" in row:
            if require_complete and not row.get("readTime"):
                raise Unavailable()
            documents.append(row["document"])
        elif i != len(rows) - 1 or not (row.get("readTime") or row.get("done") is True):
            raise Unavailable()
    if not documents:
        return NO_TRUSTED_JOB if require_complete and distinguish_absent else None
    if len(documents) != 1 or type(documents[0]) is not dict:
        raise Unavailable()
    doc = documents[0]
    name = doc.get("name")
    if type(name) is not str:
        raise Unavailable()
    job = name.rsplit("/", 1)[-1]
    prefix, _, local_id = job.partition("-")
    data = decode_fields(doc.get("fields", {}))
    if (prefix != owner_key or not is_match(local_id, JOB_ID)
            or name != db.path((COLLECTION, job))
            or sha256(job.encode("ascii")).hexdigest() != publication
            or data != {"status": "published", "owner": owner_key, "publicationId": publication}):
        return None
    options = {"require_complete": True} if require_complete else {}
    note("expert-private-review")
    review, = db.read(tx, ("expertV2PrivateReviews", job), mask=["ownerUid"], **options)
    uid = review.fields.get("ownerUid") if review else None
    if not is_match(uid, UID) or sha256(uid.encode("ascii")).hexdigest() != owner_key:
        return None
    return uid


ATTRIBUTION_BATCH = 8


def resolve_expert_owners_exact(db, tx, pairs, check, *, note=lambda *_: None):
    """Resolve already-scanned exact publication/owner-key pairs, in bounded groups.

    Every result undergoes the identical job name, exact document hash and
    private-review owner proof. An absent result remains separate from malformed
    attribution; only the existing caller may decide whether legacy fallback is
    allowed. No arbitrary owner query or public payload is returned.
    """
    if (not tx or type(pairs) is not list or any(
            not is_match(publication, DIGEST) or not is_match(owner, DIGEST)
            for publication, owner in pairs)):
        raise Unavailable()
    expected = dict(pairs)
    if len(expected) != len(pairs):
        raise Unavailable()
    output = {}
    for offset in range(0, len(pairs), ATTRIBUTION_BATCH):
        selected = dict(pairs[offset:offset + ATTRIBUTION_BATCH])
        ids = list(selected)
        check()
        if len(ids) == 1:
            publication = ids[0]
            output[publication] = resolve_expert_owner(
                db, tx, publication, selected[publication], require_complete=True,
                distinguish_absent=True, note=note)
            check()
            continue
        query = {
            "from": [{"collectionId": COLLECTION}],
            "select": {"fields": [{"fieldPath": k} for k in ("status", "owner", "publicationId")]},
            "where": {"fieldFilter": {"field": {"fieldPath": "publicationId"}, "op": "IN",
                                      "value": {"arrayValue": {"values": [{"stringValue": p} for p in ids]}}}},
            "limit": 2 * len(ids),
        }
        note("expert-attribution-query")
        rows = db.request("POST", ":runQuery", {"transaction": tx, "structuredQuery": query})
        check()
        if type(rows) is not list or not rows or len(rows) > query["limit"] + 1:
            raise Unavailable()
        found = {}
        verified = []
        for i, row in enumerate(rows):
            if type(row) is not dict:
                raise Unavailable()
            if "document" not in row:
                if i != len(rows) - 1 or not (row.get("readTime") or row.get("done") is True):
                    raise Unavailable()
                continue
            doc = row["document"]
            if type(doc) is not dict or not row.get("readTime"):
                raise Unavailable()
            data = decode_fields(doc.get("fields", {}))
            publication = data.get("publicationId")
            if publication not in selected or publication in found:
                raise Unavailable()
            owner_key = selected[publication]
            found[publication] = None
            name = doc.get("name")
            if type(name) is not str:
                raise Unavailable()
            job = name.rsplit("/", 1)[-1]
            prefix, _, local_id = job.partition("-")
            if (prefix == owner_key and is_match(local_id, JOB_ID)
                    and name == db.path((COLLECTION, job))
                    and sha256(job.encode("ascii")).hexdigest() == publication
                    and data == {"status": "published", "owner": owner_key, "publicationId": publication}):
                verified.append((publication, job))
        if verified:
            note("expert-private-review")
            reviews = db.read(tx, *(("expertV2PrivateReviews", job) for _, job in verified),
                              mask=["ownerUid"], require_complete=True)
            check()
            if len(reviews) != len(verified):
                raise Unavailable()
            for (publication, _), review in zip(verified, reviews, strict=True):
                uid = review.fields.get("ownerUid") if review else None
                if is_match(uid, UID) and sha256(uid.encode("ascii")).hexdigest() == selected[publication]:
                    found[publication] = uid
        output.update((publication, found.get(publication, NO_TRUSTED_JOB)) for publication in ids)
    return output
