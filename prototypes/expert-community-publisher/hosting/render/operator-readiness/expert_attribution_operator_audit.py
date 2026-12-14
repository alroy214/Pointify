"""Aggregates only, exact disposable demo transport, no remediation."""
from dataclasses import dataclass
import os
import re

from firestore_server import Firestore
from legacy_expert_attribution import (
    DEMO_PROJECT, PAGE_MAX, _PUBLIC, _PROOF_FIELDS, _attribute, _is_id, _query,
)

MAX_PAGES = 8
_BUCKETS = {("primary", 1): "primary_generation_1",
            ("backup", 1): "backup_generation_1",
            ("backup", 2): "backup_generation_2"}
_MISMATCH = {"existing_owner_mismatch", "invalid_trusted_job", "review_owner_mismatch",
             "render_metadata_mismatch", "recipe_mismatch", "invalid_recipe_receipt"}
_UNKNOWN = {"unexpected_public_record", "missing_trusted_job", "ambiguous_trusted_jobs",
            "missing_private_review", "original_recipe_unavailable", "ambiguous_recipe_receipt"}


@dataclass(frozen=True, slots=True)
class AttributionAudit:
    status: str
    total: int | None = None
    matched: int | None = None
    unattributed: int | None = None
    mismatched: int | None = None
    unknown: int | None = None
    missing_owner_key: int | None = None
    withdrawn: int | None = None
    generations: tuple[tuple[str, int], ...] = ()
    # Never a deployment- or gate-enablement verdict.


def audit_demo(db):
    """Complete small snapshot or bounded refusal; no IDs, bytes, scores or owner data."""
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    if (not re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host)
            or type(db) is not Firestore
            or db.url != f"http://{host}/v1/projects/{DEMO_PROJECT}/databases/(default)/documents"):
        return AttributionAudit("isolated_demo_required")

    return _bounded_inventory(db, "complete_demo_inventory")


def _bounded_inventory(db, complete_status, *, note_incomplete=lambda _: None):
    def inspect(tx):
        after = None
        counts = dict(matched=0, unattributed=0, mismatched=0, unknown=0, withdrawn=0)
        missing_owner_key = 0
        generations = {key: 0 for key in _BUCKETS.values()}
        for _ in range(MAX_PAGES):
            raw = _query(db, tx, _PUBLIC, ("status", "ownerKey", *_PROOF_FIELDS), PAGE_MAX + 1, after=after)
            ids = [key for key, _ in raw]
            if (ids != sorted(ids) or any(not _is_id(key) for key in ids)
                    or (after is not None and ids and ids[0] <= after)):
                note_incomplete("inventory_validation")
                return AttributionAudit("incomplete_inventory"), []
            for key, row in raw[:PAGE_MAX]:
                proof = _attribute(db, tx, key, row)
                if "ownerKey" not in row:
                    missing_owner_key += 1
                if proof.status == "existing_owner_verified":
                    counts["matched"] += 1
                elif proof.status == "legacy_owner_verified":
                    counts["unattributed"] += 1
                elif proof.status == "withdrawn_verified":
                    counts["withdrawn"] += 1
                elif proof.status in _MISMATCH:
                    counts["mismatched"] += 1
                elif proof.status in _UNKNOWN:
                    counts["unknown"] += 1
                else:
                    note_incomplete("inventory_validation")
                    return AttributionAudit("incomplete_inventory"), []
                if proof.status in ("existing_owner_verified", "legacy_owner_verified"):
                    bucket = _BUCKETS.get((proof.provider, proof.generation))
                    if bucket is None:
                        note_incomplete("inventory_validation")
                        return AttributionAudit("incomplete_inventory"), []
                    generations[bucket] += 1
            if len(raw) <= PAGE_MAX:
                return AttributionAudit(complete_status, sum(counts.values()), **counts,
                                        missing_owner_key=missing_owner_key,
                                        generations=tuple(sorted(generations.items()))), []
            after = ids[PAGE_MAX - 1]
        note_incomplete("inventory_limit")
        return AttributionAudit("incomplete_inventory"), []

    try:
        return db.transact(inspect, read_only=True)
    except (RuntimeError, OSError, ValueError, KeyError, TypeError):
        note_incomplete("snapshot_error")
        return AttributionAudit("incomplete_inventory")


def main():
    from dataclasses import asdict
    import json

    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    if not re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host):
        report = AttributionAudit("isolated_demo_required")
    else:
        report = audit_demo(Firestore(DEMO_PROJECT, emulator=True))
    print(json.dumps(asdict(report), sort_keys=True, separators=(",", ":")))
    return 0 if report.status == "complete_demo_inventory" else 2


if __name__ == "__main__":
    raise SystemExit(main())
