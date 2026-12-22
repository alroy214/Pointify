"""Exact-owner Recipe V2 read projection. No writes or deploy registration."""
from hashlib import sha256
import re

from firestore_server import decode_fields
from creator_portfolio_enrollment import CreatorEnrollmentUnavailable, _owner
from publication_gateway import (
    ID, UID, Unavailable, _guest_visible, _marker_visible, _owner_id,
    _owner_key, _policy, _public_artwork_title, _public_image_metadata, _read, _read_snapshot,
)


def _valid_id(value):
    return isinstance(value, str) and re.fullmatch(ID, value) is not None


def _job_page(db, txn, owner, *, limit, after):
    collection = "expertV2TrustedJobs"
    where = {"fieldFilter": {"field": {"fieldPath": "owner"}, "op": "EQUAL",
                             "value": {"stringValue": owner}}}
    query = {"from": [{"collectionId": collection}], "where": where, "limit": limit,
             "orderBy": [{"field": {"fieldPath": "__name__"}, "direction": "ASCENDING"}],
             "select": {"fields": [{"fieldPath": name} for name in
                                  ("owner", "status", "publicationId",
                                   "publicationWithdrawn", "reviewSha256")]}}
    if after is not None:
        query["startAt"] = {"values": [{"referenceValue": db.path(f"{collection}/{owner}-{after}")}],
                            "before": False}
    rows = db.client.request("POST", ":runQuery", {"transaction": txn, "structuredQuery": query})
    result = []
    previous = after or ""
    for row in rows:
        if "document" not in row:
            if not {"readTime", "skippedResults"} & row.keys():
                raise Unavailable()
            continue
        doc = row["document"]
        job = doc["name"].rsplit("-", 1)[-1]
        if (not _valid_id(job) or job <= previous
                or doc["name"] != db.path(f"{collection}/{owner}-{job}")):
            raise Unavailable()
        fields = decode_fields(doc["fields"])
        if fields.get("owner") != owner:
            raise Unavailable()
        result.append((job, fields))
        previous = job
    if len(result) > limit:
        raise Unavailable()
    return result


def page_owned_recipe_publications(db, uid, *, limit=10, after=None, include_credit=False):
    """Caller must derive uid from verified auth, never viewer input or display name.

    Pagination bounds raw jobs, so an empty page may still carry a continuation.
    The caller must follow it, rather than mistake hidden/withdrawn history for
    completion. A cursor contains only the opaque job ID; owner is reapplied on
    every page and both ownership and erasure are checked in the same snapshot.
    """
    if (type(uid) is not str or UID.fullmatch(uid) is None
            or type(include_credit) is not bool or type(limit) is not int or not 1 <= limit <= 20
            or (after is not None and not _valid_id(after))):
        raise ValueError()
    owner = sha256(uid.encode()).hexdigest()

    def inspect(txn):
        community, expert = _read(db, ("config/community", "config/expertRecipeQueue"),
                                  txn, native_writer_uid=uid)
        _policy(community, expert, uid, public=True)
        if owner not in _marker_visible(db, [owner], txn):
            return {"items": [], "nextCursor": None}
        jobs = _job_page(db, txn, owner, limit=limit + 1, after=after)
        checked = []
        for job, state in jobs[:limit]:
            digest = state.get("reviewSha256")
            if (state.get("status") != "published" or state.get("publicationWithdrawn", False) is not False
                    or not _valid_id(digest)):
                continue
            publication = sha256(_owner_id(uid, job)[1].encode()).hexdigest()
            if state.get("publicationId") != publication:
                continue
            checked.append((publication, digest))
        generation = None
        metadata_mask = ["status", "ownerKey", "publicationVisibility", "mime", "sha256", "hotspotX", "hotspotY"]
        if include_credit and checked:
            try:
                generation, _ = _owner(db.client, txn, uid)
            except CreatorEnrollmentUnavailable:
                pass
            metadata_mask += ["publicArtworkTitle", "publicCreditGeneration"]
        docs = _read(db, tuple(f"expertV2PublicMedia/{ident}" for ident, _ in checked), txn,
                     mask=metadata_mask) if checked else []
        items = []
        for (ident, digest), record in zip(checked, docs, strict=True):
            if (record and _owner_key(record) == owner and _guest_visible(expert, record, {owner})
                    and record.get("sha256") == digest):
                item = {"id": ident} | _public_image_metadata(record)
                if (include_credit and generation is not None
                        and type(record.get("publicCreditGeneration")) is int
                        and record["publicCreditGeneration"] == generation
                        and "publicArtworkTitle" in record):
                    try:
                        item["publicArtworkTitle"] = _public_artwork_title(record["publicArtworkTitle"])
                    except ValueError:
                        pass
                items.append(item)
        return {"items": items, "nextCursor": jobs[limit - 1][0] if len(jobs) > limit else None}

    return _read_snapshot(db, inspect)
