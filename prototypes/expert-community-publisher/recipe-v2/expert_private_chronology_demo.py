"""Synthetic read-only eligibility. Never a cleanup or completion signal."""
from dataclasses import dataclass
import os
import re

from account_erasure import Lease, Phase, Rejected
from erasure_store import FirestoreErasureStore
from expert_atomic_retirement_demo import PIN_COLLECTION, _PIN_FIELDS, _WRITER_FIXTURE
from expert_erasure_plan import _PROJECT
from expert_retirement_receipt import TrustedPreflight, _observe
from expert_retirement_seal_demo import SEAL_COLLECTION, _FIELDS
from firestore_server import Firestore
from legacy_expert_attribution import _is_id


@dataclass(frozen=True, slots=True)
class PrivateEvidenceBoundary:
    status: str
    limitations: tuple[str, ...] = (
        "private_job_and_review_evidence_still_retained",
        "retirement_receipt_still_retained",
        "other_private_quota_legacy_and_auth_coverage_unverified",
    )


def observe_private_boundary(db, store, lease, *, original_generation, preflight):
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    endpoint = f"http://{host}/v1/projects/{_PROJECT}/databases/(default)/documents"
    if (not re.fullmatch(r"127\.0\.0\.1:[1-9][0-9]{0,4}", host)
            or type(db) is not Firestore or db.url != endpoint or type(store) is not FirestoreErasureStore
            or store._db is not db or store._demo is not True or type(lease) is not Lease
            or type(lease.owner_uid) is not str or not re.fullmatch(r"fixture_[a-f0-9]{32}", lease.owner_uid)):
        return PrivateEvidenceBoundary("isolated_fixture_required")
    if (type(original_generation) is not int or original_generation < 1
            or type(preflight) is not TrustedPreflight
            or not all(_is_id(v) for v in (preflight.snapshot, preflight.successor, preflight.ancestry))):
        return PrivateEvidenceBoundary("unverified_preflight")
    if lease.progress.phase is Phase.EXPERT_PENDING:
        def pending(tx):
            pinned = store.assert_current_in_transaction(tx, lease)
            return ("preserve_sources_until_public_evidence_sealed"
                    if pinned == original_generation else "generation_mismatch"), []
        try:
            return PrivateEvidenceBoundary(db.transact(pending, read_only=True))
        except Rejected:
            return PrivateEvidenceBoundary("lease_rejected")
    if lease.progress.phase is not Phase.EXPERT_PUBLIC:
        return PrivateEvidenceBoundary("unsupported_progress")

    def check_seal(tx, receipt_version):
        pins, seal = db.read(tx, (PIN_COLLECTION, lease.key), (SEAL_COLLECTION, lease.key),
                            mask=sorted(set(_PIN_FIELDS + _FIELDS)))
        common = dict(operation=lease.key, generation=original_generation, snapshot=preflight.snapshot,
                      successor=preflight.successor, ancestry=preflight.ancestry)
        if (pins is None or type(pins.fields.get("generation")) is not int
                or pins.fields != common | {"writer": _WRITER_FIXTURE}):
            return "independent_fixture_pin_missing_or_changed"
        if seal is None:
            return "public_seal_required"
        if (type(seal.fields.get("schema")) is not int or type(seal.fields.get("generation")) is not int
                or seal.fields != common | {"schema": 1, "receiptVersion": receipt_version}):
            return "public_seal_mismatch"
        if store.assert_current_in_transaction(tx, lease) != original_generation:
            return "generation_mismatch"
        return "eligible_for_private_rehearsal_only"

    return PrivateEvidenceBoundary(
        _observe(db, store, lease, original_generation, preflight, read_after=check_seal))
