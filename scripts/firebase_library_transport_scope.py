"""Exact server-only read scope for the protected fixed top-three snapshot."""
import re

from firebase_library_source_snapshot import COLLECTIONS, PREFIX, _transaction, allows_library_query

HEX = "[a-f0-9]{64}"
UID = "[A-Za-z0-9_-]{1,128}"
DESIGN = UID + "_(?:10|[1-9])"
DOCS = {
    "config": r"(?:community|communityGallery)",
    "designs": DESIGN,
    "expertV2PublicMedia": HEX,
    "expertV2PrivateReviews": HEX + "-[A-Za-z0-9_-]{1,128}",
    "communityAccountErasureAccountGenerations": UID,
    "communityAccountErasureOperations": "[A-Fa-f0-9]{64}",
    "communityAccountErasureOwnerFences": "[A-Fa-f0-9]{64}",
    "communityVectorAccountVisibility": UID,
    "communityVectorOwnerVisibility": UID,
    "communityAccountVisibility": HEX,
    "regularGalleryStableSlots": HEX,
    "regularGalleryStableReverse": HEX,
    "regularGalleryHeads": DESIGN,
    "regularGalleryOperations": HEX,
    "regularGalleryFinalOperations": HEX,
    "regularGalleryCurrent": HEX,
    "regularGalleryCanonicalPng": HEX,
    "regularGalleryCanonicalProfile": HEX,
}
MASK_FIELDS = {
    "enabled", "publicReadEnabled", "status", "ownerUid", "publishedAt", "hasImage", "version", "pointer",
    "ownerKey", "mime", "hotspotX", "hotspotY", "publicationVisibility", "createdAtMs", "state", "payload", "sha256",
}


def _attribution(body):
    if set(body) != {"transaction", "structuredQuery"}:
        return False
    try:
        query = body["structuredQuery"]
        publication = query["where"]["fieldFilter"]["value"]["stringValue"]
        if type(publication) is not str or re.fullmatch(HEX, publication) is None:
            return False
        return (type(query.get("limit")) is int and query == {
            "from": [{"collectionId": "expertV2TrustedJobs"}],
            "select": {"fields": [{"fieldPath": k} for k in ("status", "owner", "publicationId")]},
            "where": {"fieldFilter": {"field": {"fieldPath": "publicationId"}, "op": "EQUAL",
                                      "value": {"stringValue": publication}}},
            "limit": 2,
        })
    except (KeyError, TypeError, AttributeError):
        return False


def _batched_attribution(body):
    if set(body) != {"transaction", "structuredQuery"}:
        return False
    try:
        query = body["structuredQuery"]
        values = query["where"]["fieldFilter"]["value"]["arrayValue"]["values"]
        if type(values) is not list or not 2 <= len(values) <= 8:
            return False
        ids = [item["stringValue"] for item in values]
        if (not all(type(value) is str and re.fullmatch(HEX, value) for value in ids)
                or len(set(ids)) != len(ids)):
            return False
        return type(query.get("limit")) is int and query == {
            "from": [{"collectionId": "expertV2TrustedJobs"}],
            "select": {"fields": [{"fieldPath": k} for k in ("status", "owner", "publicationId")]},
            "where": {"fieldFilter": {"field": {"fieldPath": "publicationId"}, "op": "IN",
                                      "value": {"arrayValue": {"values": [{"stringValue": p} for p in ids]}}}},
            "limit": 2 * len(ids),
        }
    except (KeyError, TypeError, AttributeError):
        return False


def _document(name):
    if type(name) is not str or not name.startswith(PREFIX + "/"):
        return False
    parts = name[len(PREFIX) + 1:].split("/")
    return len(parts) == 2 and parts[0] in DOCS and re.fullmatch(DOCS[parts[0]], parts[1]) is not None


def allows_catalog_operation(method, suffix, body):
    if method != "POST" or type(body) is not dict:
        return False
    if suffix == ":beginTransaction":
        return body == {"options": {"readOnly": {}}}
    if not _transaction(body.get("transaction")):
        return False
    if suffix == ":rollback":
        return set(body) == {"transaction"}
    if suffix == ":runQuery":
        return allows_library_query(body) or _attribution(body) or _batched_attribution(body)
    if suffix != ":batchGet" or set(body) not in ({"transaction", "documents"}, {"transaction", "documents", "mask"}):
        return False
    docs = body["documents"]
    if type(docs) is not list or not 1 <= len(docs) <= 16:
        return False
    # Private sidecars only in one bounded homogeneous batch of exact opaque IDs;
    # never a query/list, selector mask, duplicate, or mixed-purpose batch.
    legacy = PREFIX + "/regularGalleryLegacyDerived/"
    if any(type(doc) is str and doc.startswith(legacy) for doc in docs):
        return (len(docs) <= 3 and "mask" not in body
                and all(type(doc) is str and re.fullmatch(re.escape(legacy) + HEX, doc) is not None for doc in docs)
                and len(set(docs)) == len(docs))
    # Native Regular assets resolve an optional replacement from the exact
    # already-reviewed stable binding and immutable operation receipt. Admit
    # only the two singleton, unmasked, opaque reads used by that proof.
    replacement = PREFIX + "/regularGalleryReplacement"
    if any(type(doc) is str and doc.startswith(replacement) for doc in docs):
        return (len(docs) == 1 and "mask" not in body
                and type(docs[0]) is str
                and re.fullmatch(re.escape(replacement) + r"(?:Heads|Operations)/" + HEX, docs[0]) is not None)
    if not all(_document(doc) for doc in docs):
        return False
    if len(set(docs)) != len(docs):
        return False
    if "mask" not in body:
        return True
    mask = body["mask"]
    if type(mask) is not dict or set(mask) != {"fieldPaths"}:
        return False
    paths = mask["fieldPaths"]
    if paths == list(COLLECTIONS["designs"][1]):
        # Only the exact already-public Regular projection is permitted.
        return len(docs) == 1 and docs[0].startswith(PREFIX + "/designs/")
    return (type(paths) is list and 1 <= len(paths) <= 16
            and all(type(key) is str and key in MASK_FIELDS for key in paths) and len(set(paths)) == len(paths))
