"""Bounded, read-only legacy Expert V2 attribution evidence, demo transport only."""
from dataclasses import dataclass
from hashlib import sha256
import json
import os
import re

from firestore_server import STAMP, Timestamp, decode_fields, encode
from validate_recipe import validate_recipe

DEMO_PROJECT = "demo-pointify-attribution"
PAGE_MAX = 10
_PUBLIC = "expertV2PublicMedia"
_JOBS = "expertV2TrustedJobs"
_REVIEWS = "expertV2PrivateReviews"
_SLOTS = "expertRecipeRequests"
_ID = re.compile(r"[0-9a-f]{64}")
_JOB = re.compile(r"([0-9a-f]{64})-([0-9a-f]{64})")
_UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_TYPES = ("image/png", "image/gif")
_PROOF_FIELDS = ("mime", "sha256", "hotspotX", "hotspotY")


class InventoryUnavailable(RuntimeError):
    """Operator needs a trusted source/schema review; do not guess or write."""


@dataclass(frozen=True, slots=True)
class Attribution:
    publication_id: str
    status: str
    owner_key: str | None = None
    provider: str | None = None
    generation: int | None = None


@dataclass(frozen=True, slots=True)
class InventoryPage:
    results: tuple[Attribution, ...]
    next_cursor: str | None


def _is_id(value):
    return type(value) is str and _ID.fullmatch(value) is not None


def _query(db, tx, collection, fields, limit, *, value=None, after=None):
    query = {
        "from": [{"collectionId": collection}], "limit": limit,
        "select": {"fields": [{"fieldPath": name} for name in fields]},
    }
    if value is not None:
        query["where"] = {"fieldFilter": {
            "field": {"fieldPath": "publicationId"}, "op": "EQUAL", "value": encode(value),
        }}
    if collection == _PUBLIC:
        query["orderBy"] = [{"field": {"fieldPath": "__name__"}, "direction": "ASCENDING"}]
        if after is not None:
            query["startAt"] = {"values": [{"referenceValue": db.path((collection, after))}], "before": False}
    rows = db.request("POST", ":runQuery", {"structuredQuery": query, "transaction": tx})
    found = []
    for row in rows:
        if "document" not in row:
            continue
        doc = row["document"]
        name = doc["name"].rsplit("/", 1)[-1]
        if doc["name"] != db.path((collection, name)):
            raise InventoryUnavailable("unexpected results outside the audited path")
        found.append((name, decode_fields(doc.get("fields", {}))))
    if len(found) > limit or len({name for name, _ in found}) != len(found):
        raise InventoryUnavailable("unexpected inventory query result")
    return found


def _metadata(row):
    if row.get("mime") not in _TYPES or not _is_id(row.get("sha256")):
        return None
    if any(type(row.get(k)) not in (int, float) or not 0 <= row[k] < 1 for k in ("hotspotX", "hotspotY")):
        return None
    return tuple(row[k] for k in _PROOF_FIELDS)


def _recipe_proof(db, tx, uid, job_id, claimed_digest, expected_mime):
    paths = tuple((_SLOTS, uid, "slots", str(slot)) for slot in range(1, 11))
    rows = db.read(tx, *paths, mask=["ownerUid", "createdAt", "recipe"])
    candidates = []
    for slot, row in enumerate(rows, 1):
        if row is None:
            continue
        ts = row.fields.get("createdAt")
        if type(ts) is not Timestamp or not STAMP.fullmatch(ts.value):
            continue
        if sha256(f"{slot}:{ts.value}".encode()).hexdigest() == job_id:
            candidates.append(row.fields)
    if not candidates:
        return "original_recipe_unavailable"
    if len(candidates) != 1:
        return "ambiguous_recipe_receipt"
    receipt = candidates[0]
    if receipt.get("ownerUid") != uid:
        return "invalid_recipe_receipt"
    raw = receipt.get("recipe")
    try:
        recipe = validate_recipe(raw)
    except ValueError:
        return "invalid_recipe_receipt"
    digest = sha256(json.dumps(raw, sort_keys=True, separators=(",", ":")).encode()).hexdigest()
    if digest != claimed_digest or _TYPES[recipe.format] != expected_mime:
        return "recipe_mismatch"
    return None


def _feed_excludes(db, tx, publication_id):
    name = db.path(("expertV2PublicFeed", "recent"))
    rows = db.request("POST", ":batchGet", {
        "documents": [name], "transaction": tx, "mask": {"fieldPaths": ["ids"]},
    })
    # The generic Firestore reader cannot distinguish an omitted row from
    # explicit absence. Only an exact response proves exclusion.
    if type(rows) is not list or len(rows) != 1 or type(rows[0]) is not dict:
        return False
    row = rows[0]
    if "missing" in row:
        return row["missing"] == name and "found" not in row
    doc = row.get("found")
    if type(doc) is not dict or doc.get("name") != name or type(doc.get("fields")) is not dict:
        return False
    ids = decode_fields(doc["fields"]).get("ids")
    return (type(ids) is list and len(ids) <= 20 and all(map(_is_id, ids))
            and len(set(ids)) == len(ids) and publication_id not in ids)


def _attribute(db, tx, publication_id, public):
    def result(status, owner_key=None):
        return Attribution(publication_id, status, owner_key)

    withdrawn = public.get("status") == "withdrawn"
    public_meta = _metadata(public)
    if withdrawn:
        # The audit only reads projected metadata. A valid tombstone proves
        # retirement for this catalog path, never existence of active media.
        if set(public) != {"status", "ownerKey"} or not _is_id(public["ownerKey"]):
            return result("unexpected_public_record")
    elif public.get("status") != "published" or public_meta is None:
        return result("unexpected_public_record")
    hits = _query(db, tx, _JOBS,
                  ("owner", "publicationId", "status", "digest", "reviewSha256", "provider", "generation",
                   "publicationWithdrawn"),
                  2, value=publication_id)
    if not hits:
        return result("missing_trusted_job")
    if len(hits) != 1:
        return result("ambiguous_trusted_jobs")
    identifier, job = hits[0]
    match = _JOB.fullmatch(identifier)
    if (not match or job.get("publicationId") != publication_id
            or job.get("owner") != match[1]
            or sha256(identifier.encode()).hexdigest() != publication_id
            or job.get("status") != "published" or not _is_id(job.get("digest"))
            or type(job.get("generation")) is not int
            or (job.get("provider"), job["generation"]) not in (("primary", 1), ("backup", 1), ("backup", 2))):
        return result("invalid_trusted_job")
    existing = "ownerKey" in public
    if existing and public["ownerKey"] != match[1]:
        return result("existing_owner_mismatch")
    if withdrawn:
        if job.get("publicationWithdrawn") is not True:
            return result("invalid_trusted_job")
        if not _feed_excludes(db, tx, publication_id):
            return result("unexpected_public_record")
        return result("withdrawn_verified")
    if "publicationWithdrawn" in job:
        return result("invalid_trusted_job")
    review, = db.read(tx, (_REVIEWS, identifier), mask=["ownerUid", *_PROOF_FIELDS])
    if review is None:
        return result("missing_private_review")
    uid = review.fields.get("ownerUid")
    if type(uid) is not str or not _UID.fullmatch(uid) or sha256(uid.encode()).hexdigest() != match[1]:
        return result("review_owner_mismatch")
    if public_meta != _metadata(review.fields) or job.get("reviewSha256") != public["sha256"]:
        return result("render_metadata_mismatch")
    problem = _recipe_proof(db, tx, uid, match[2], job["digest"], public["mime"])
    if problem:
        return result(problem)
    return Attribution(publication_id, "existing_owner_verified" if existing else "legacy_owner_verified",
                       match[1], job["provider"], job["generation"])


def inventory_page(db, *, after=None, limit=PAGE_MAX):
    """No backfill, HTTP route, public endpoint, live data, payload bytes or raw UID output."""
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    if (not re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host)
            or getattr(db, "url", None) != f"http://{host}/v1/projects/{DEMO_PROJECT}/databases/(default)/documents"):
        raise InventoryUnavailable("only the isolated attribution demo transport is enabled")
    if type(limit) is not int or not 1 <= limit <= PAGE_MAX or (after is not None and not _is_id(after)):
        raise InventoryUnavailable("invalid or unbounded inventory cursor")

    def inspect(tx):
        rows = _query(db, tx, _PUBLIC, ("status", "ownerKey", *_PROOF_FIELDS), limit + 1, after=after)
        if any(not _is_id(name) for name, _ in rows):
            raise InventoryUnavailable("noncanonical media ID; review the historical catalog first")
        ids = [name for name, _ in rows]
        if ids != sorted(ids) or (after is not None and ids and after >= ids[0]):
            raise InventoryUnavailable("inventory cursor did not advance")
        results = tuple(_attribute(db, tx, key, data) for key, data in rows[:limit])
        return InventoryPage(results, results[-1].publication_id if len(rows) > limit else None), []

    return db.transact(inspect, read_only=True)
