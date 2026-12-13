"""Synthetic, read-only proof for typed Expert V2 retirement receipts."""
from dataclasses import dataclass
from hashlib import sha256
import os
import re

from expert_erasure_plan import _attribution_digest, _PROJECT
from expert_erasure_inventory import _COUNTS, _FEED, MAX_ROWS
from firestore_server import STAMP
from legacy_expert_attribution import _JOB, _JOBS, _PUBLIC, _REVIEWS, _UID, _is_id

COLLECTION = "expertV2ErasureRetirementReceipts"
_FIELDS = ("schema", "operation", "generation", "snapshot", "successor", "ancestry", "published")
_ITEM = {"job", "jobVersion", "reviewVersion"}


@dataclass(frozen=True, slots=True)
class TrustedPreflight:
    """A future caller must durably pin these exact trusted preflight digests."""
    snapshot: str
    successor: str
    ancestry: str


def verify_retired(db, operations, lease, *, original_generation, preflight):
    """Fixture conformance, not evidence of a deployed cleanup writer.

    A missing or invalid receipt never converts missing data into retirement.
    Return status only: do not return owner keys, media IDs or receipts.
    """
    return _observe(db, operations, lease, original_generation, preflight)


def _observe(db, operations, lease, original_generation, preflight, *, demo_seal=None, read_after=None):
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    if (not re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host)
            or getattr(db, "url", None) != f"http://{host}/v1/projects/{_PROJECT}/databases/(default)/documents"
            or getattr(operations, "_db", None) is not db or getattr(operations, "_demo", None) is not True):
        return "isolated_demo_required"
    if (type(preflight) is not TrustedPreflight or not all(
            _is_id(x) for x in (preflight.snapshot, preflight.successor, preflight.ancestry))):
        return "unverified_preflight"
    if (type(original_generation) is not int or original_generation < 1
            or not _is_id(getattr(lease, "key", None))
            or type(getattr(lease, "owner_uid", None)) is not str or not _UID.fullmatch(lease.owner_uid)
            or getattr(getattr(lease, "progress", None), "phase", None) != "expert_public"
            or lease.progress.cursor is not None or lease.progress.blocked):
        return "unsupported_progress"
    owner = sha256(lease.owner_uid.encode()).hexdigest()

    def inspect(tx):
        status, source_version = check(tx)
        if status == "typed_retirement_evidence":
            if demo_seal is not None:
                return demo_seal(tx, source_version)
            if read_after is not None:
                return read_after(tx, source_version), []
        return status, []

    def check(tx):
        if operations.assert_current_in_transaction(tx, lease) != original_generation:
            return "generation_mismatch", None
        row, = db.read(tx, (COLLECTION, lease.key), mask=list(_FIELDS))
        if row is None:
            return "retirement_unproven", None
        data = row.fields
        if (set(data) != set(_FIELDS) or type(data["schema"]) is not int or data["schema"] != 1
                or data["operation"] != lease.key or type(data["generation"]) is not int
                or data["generation"] != original_generation
                or (data["snapshot"], data["successor"], data["ancestry"]) != (
                    preflight.snapshot, preflight.successor, preflight.ancestry)
                or type(data["published"]) is not list or not 1 <= len(data["published"]) <= MAX_ROWS):
            return "invalid_retirement_receipt", None
        references = []
        for item in data["published"]:
            if (type(item) is not dict or set(item) != _ITEM or type(item["job"]) is not str
                    or not (match := _JOB.fullmatch(item["job"])) or match[1] != owner
                    or any(type(item[k]) is not str or not STAMP.fullmatch(item[k])
                           for k in ("jobVersion", "reviewVersion"))):
                return "invalid_retirement_receipt", None
            references.append((item["job"], item["jobVersion"], item["reviewVersion"]))
        keys = [key for key, _, _ in references]
        if keys != sorted(set(keys)) or _attribution_digest(preflight.snapshot, references) != preflight.ancestry:
            return "invalid_retirement_receipt", None
        count, feed = db.read(tx, (_COUNTS, owner), (_FEED, "recent"), mask=["active", "ids"])
        ids = [] if feed is None else feed.fields.get("ids")
        if (type(ids) is not list or len(ids) > 20 or any(not _is_id(x) for x in ids)
                or len(ids) != len(set(ids))):
            return "invalid_feed", None
        if count is not None:
            return "owner_count_remains", None
        for key, job_version, review_version in references:
            media = sha256(key.encode()).hexdigest()
            job, review, public = db.read(tx, (_JOBS, key), (_REVIEWS, key), (_PUBLIC, media),
                                          mask=["owner", "ownerUid", "status", "publicationId"])
            if (job is None or job.version != job_version or job.fields != {
                    "owner": owner, "status": "published", "publicationId": media}
                    or review is None or review.version != review_version
                    or review.fields != {"ownerUid": lease.owner_uid}):
                return "attribution_changed", None
            if public is not None or media in ids:
                return "public_projection_remains", None
        if operations.assert_current_in_transaction(tx, lease) != original_generation:
            return "generation_mismatch", None
        return "typed_retirement_evidence", row.version

    from account_erasure import Rejected
    try:
        return db.transact(inspect, read_only=demo_seal is None)
    except Rejected:
        return "lease_rejected"
    except (RuntimeError, OSError, ValueError, KeyError, TypeError):
        return "retirement_unavailable"
