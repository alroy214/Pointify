"""Loopback-only, lease-bound dry proof of Expert V2 mutation scope."""
from dataclasses import dataclass
from hashlib import sha256
import json
import os
import re

from expert_erasure_inventory import _COUNTS, _FEED, _scan
from legacy_expert_attribution import _JOBS, _PUBLIC, _REVIEWS, _UID

_PROJECT = "demo-pointify-erasure"
_PHASES = {"expert_pending", "expert_public"}
_HEX = re.compile(r"[a-f0-9]{64}")
_READ_MASKS = {
    _JOBS: ["owner", "status", "publicationId"],
    _REVIEWS: ["ownerUid"],
    _PUBLIC: ["ownerKey", "status"],
    _COUNTS: ["active"],
    _FEED: ["ids"],
}


@dataclass(frozen=True, slots=True)
class DryExpertPlan:
    status: str
    digest: str | None = None
    jobs: int = 0
    reviews: int = 0
    media: int = 0
    recent_removals: int = 0
    owner_count_removal: bool = False


def plan(db, operations, lease, *, original_generation, previous_digest=None):
    """Re-read the bounded evidence under the trusted #159 lease, without writes.

    original_generation is the internally pinned identity generation (not
    request input). A previous digest is a check, never an authorization.
    """
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    if (not re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host)
            or getattr(db, "url", None) != f"http://{host}/v1/projects/{_PROJECT}/databases/(default)/documents"
            or getattr(operations, "_db", None) is not db
            or getattr(operations, "_demo", None) is not True):
        return DryExpertPlan("isolated_demo_required")
    if type(original_generation) is not int or original_generation < 1:
        return DryExpertPlan("invalid_generation")
    if previous_digest is not None and (type(previous_digest) is not str or not _HEX.fullmatch(previous_digest)):
        return DryExpertPlan("invalid_digest")
    if (type(getattr(lease, "owner_uid", None)) is not str or not _UID.fullmatch(lease.owner_uid)
            or getattr(getattr(lease, "progress", None), "phase", None) not in _PHASES
            or lease.progress.cursor is not None or lease.progress.blocked):
        return DryExpertPlan("unsupported_progress")
    owner = sha256(lease.owner_uid.encode()).hexdigest()

    def inspect(tx):
        generation = operations.assert_current_in_transaction(tx, lease)
        if type(generation) is not int or generation != original_generation:
            return DryExpertPlan("generation_mismatch"), []
        evidence = _scan(db, tx, lease.owner_uid, owner)
        if evidence.status != "covered_snapshot":
            return DryExpertPlan(evidence.status), []
        # The shared feed is observed even if no subject entry is recent. Its
        # version and ordered references prevent reusing an obsolete proposal.
        target_groups = {
            _JOBS: evidence.jobs, _REVIEWS: evidence.reviews, _PUBLIC: evidence.media,
            _COUNTS: (owner,), _FEED: ("recent",),
        }
        versions = []
        for collection, identifiers in target_groups.items():
            paths = tuple((collection, key) for key in identifiers)
            records = db.read(tx, *paths, mask=_READ_MASKS[collection])
            for key, row in zip(identifiers, records, strict=True):
                if row is None and (collection not in {_FEED, _COUNTS}
                                    or (collection == _COUNTS and evidence.count_present)
                                    or (collection == _FEED and evidence.recent)):
                    return DryExpertPlan("inconsistent_snapshot"), []
                versions.append((collection, key, None if row is None else row.version))
        # No paths, identities, generation, or neighbor IDs escape the dry plan.
        if operations.assert_current_in_transaction(tx, lease) != generation:
            return DryExpertPlan("generation_mismatch"), []
        digest = sha256(json.dumps(
            [lease.key, lease.token, generation, lease.progress.phase, versions, evidence.recent],
            separators=(",", ":"),
        ).encode()).hexdigest()
        if previous_digest is not None and previous_digest != digest:
            return DryExpertPlan("stale_snapshot"), []
        return DryExpertPlan("dry_plan_only", digest, len(evidence.jobs), len(evidence.reviews),
                             len(evidence.media), len(evidence.recent), evidence.count_present), []

    # #159 deliberately refuses invalid/expired leases. Import locally so this
    # source leaf does not need to copy that sibling branch's implementation.
    from account_erasure import Rejected
    try:
        return db.transact(inspect, read_only=True)
    except Rejected:
        return DryExpertPlan("lease_rejected")
    except (RuntimeError, OSError, ValueError, KeyError, TypeError):
        return DryExpertPlan("unavailable_inventory")
