"""Joined, non-atomic known-scope observation; never account completion."""
from dataclasses import dataclass
from hashlib import sha256
import os
import re

from account_erasure import Lease, Phase, Rejected
from erasure_private_backup import PrivateBackupErasure
from erasure_store import FirestoreErasureStore
from expert_erasure_inventory import _COUNTS, _FEED, MAX_ROWS
from expert_erasure_plan import _attribution_digest, _PROJECT
from expert_retirement_receipt import COLLECTION, TrustedPreflight
from expert_retirement_seal_demo import SEAL_COLLECTION
from firestore_server import Firestore, FirestoreError, STAMP
from legacy_expert_attribution import _attribute, _is_id, _JOB, _JOBS, _PUBLIC, _PROOF_FIELDS, _query, _REVIEWS
from vector_verify_preflight_demo import VectorVerifyPreflightDemo

_BLOCKERS = ("expert_pending_and_receipt_cleanup_unverified", "unsupported_legacy_and_quota_coverage",
             "auth_not_verified_or_removed", "no_shared_snapshot_or_live_writer_proof")


@dataclass(frozen=True, slots=True)
class JoinedObservation:
    known_public_vector_backup_clear: bool
    findings: tuple[str, ...]
    limitations: tuple[str, ...] = _BLOCKERS


def _expert(db, store, lease, generation, expected):
    owner = sha256(lease.owner_uid.encode()).hexdigest()

    def check(tx):
        if store.assert_current_in_transaction(tx, lease) != generation:
            raise Rejected("generation changed")
        reasons = set()
        seals = ["schema", "operation", "generation", "snapshot", "successor", "ancestry", "receiptVersion"]
        seal, = db.read(tx, (SEAL_COLLECTION, lease.key), mask=seals)
        receipt, = db.read(tx, (COLLECTION, lease.key), mask=seals[:-1] + ["published"])
        if not seal or not receipt or not STAMP.fullmatch(receipt.version):
            return {"expert_sealed_evidence_missing_or_changed"}, []
        shared = dict(schema=1, operation=lease.key, generation=generation, snapshot=expected.snapshot,
                      successor=expected.successor, ancestry=expected.ancestry)
        refs = receipt.fields.get("published")
        if (seal.fields != shared | {"receiptVersion": receipt.version}
                or {k: receipt.fields.get(k) for k in shared} != shared
                or any(type(row.fields.get(k)) is not int for row in (seal, receipt) for k in ("schema", "generation"))
                or type(refs) is not list or not 1 <= len(refs) <= MAX_ROWS):
            return {"expert_sealed_evidence_missing_or_changed"}, []
        projected = []
        for ref in refs:
            if (type(ref) is not dict or set(ref) != {"job", "jobVersion", "reviewVersion"}
                    or type(ref["job"]) is not str or not (match := _JOB.fullmatch(ref["job"]))
                    or match[1] != owner
                    or any(type(ref[k]) is not str or not STAMP.fullmatch(ref[k])
                           for k in ("jobVersion", "reviewVersion"))):
                return {"expert_sealed_evidence_missing_or_changed"}, []
            projected.append((ref["job"], ref["jobVersion"], ref["reviewVersion"]))
        keys = [k for k, _, _ in projected]
        if keys != sorted(set(keys)) or _attribution_digest(expected.snapshot, projected) != expected.ancestry:
            return {"expert_sealed_evidence_missing_or_changed"}, []
        owned_ids = {sha256(k.encode()).hexdigest() for k in keys}
        feed = _query(db, tx, _FEED, ("ids",), 2)
        ids = feed[0][1].get("ids") if feed else []
        if (len(feed) > 1 or (feed and feed[0][0] != "recent") or type(ids) is not list
                or len(ids) > 20 or any(not _is_id(x) for x in ids) or len(ids) != len(set(ids))):
            return {"expert_public_inventory_incomplete"}, []
        media = _query(db, tx, _PUBLIC, ("status", "ownerKey", *_PROOF_FIELDS), MAX_ROWS + 1)
        if len(media) > MAX_ROWS:
            return {"expert_public_inventory_incomplete"}, []
        count, = db.read(tx, (_COUNTS, owner), mask=["active"])
        if count is not None:
            reasons.add("expert_public_count_present")
        if owned_ids.intersection(ids):
            reasons.add("expert_public_feed_reference_present")
        if not set(ids) <= {k for k, _ in media}:
            reasons.add("expert_public_feed_unresolved")
        for key, row in media:
            if key in owned_ids:
                reasons.add("expert_public_media_present")
            if not _is_id(key):
                reasons.add("expert_public_attribution_unknown")
            else:
                proof = _attribute(db, tx, key, row)
                if proof.owner_key is None:
                    reasons.add("expert_public_attribution_unknown")
                elif proof.owner_key == owner:
                    reasons.add("expert_public_media_present")
        # These records are expected to remain at this boundary, not ignored.
        for key, job_version, review_version in projected:
            job, review = db.read(tx, (_JOBS, key), (_REVIEWS, key), mask=["owner", "ownerUid"])
            if job is not None or review is not None:
                reasons.add("expert_private_source_retained")
                if (job is None or job.version != job_version or job.fields.get("owner") != owner
                        or review is None or review.version != review_version
                        or review.fields.get("ownerUid") != lease.owner_uid):
                    reasons.add("expert_private_source_changed")
        return reasons, []

    return db.transact(check, read_only=True)


def observe_joined(db, store, lease, *, original_generation, preflight, demo_quiesced):
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    endpoint = f"http://{host}/v1/projects/{_PROJECT}/databases/(default)/documents"
    if (not re.fullmatch(r"127\.0\.0\.1:[1-9][0-9]{0,4}", host)
            or type(db) is not Firestore or db.url != endpoint or type(store) is not FirestoreErasureStore
            or store._db is not db or store._demo is not True or type(lease) is not Lease
            or type(lease.owner_uid) is not str or not re.fullmatch(r"fixture_[a-f0-9]{32}", lease.owner_uid)
            or lease.progress.phase is not Phase.VERIFY or lease.progress.cursor is not None
            or lease.progress.blocked or type(original_generation) is not int or original_generation < 1
            or type(preflight) is not TrustedPreflight
            or not all(_is_id(v) for v in (preflight.snapshot, preflight.successor, preflight.ancestry))):
        raise Rejected("isolated fixture VERIFY context required")

    def bracket():
        pinned = db.transact(lambda tx: (store.assert_current_in_transaction(tx, lease), []), read_only=True)
        if pinned != original_generation or demo_quiesced(lease) is not True:
            raise Rejected("fixture identity or writer evidence changed")

    bracket()
    args = dict(lookup_generation=lambda uid: original_generation if uid == lease.owner_uid else None,
                writes_quiesced=demo_quiesced)
    vector = VectorVerifyPreflightDemo(store, **args).observe(lease)
    reasons = {"vector_" + name for name in vector.findings}
    if not vector.complete_for_scope and not vector.findings:
        reasons.add("vector_inventory_incomplete")
    try:
        backup = PrivateBackupErasure(store, **args).verify_absence(lease)
        if backup.associated_data_found:
            reasons.add("backup_current_snapshot_present")
    except (Rejected, FirestoreError, ValueError, KeyError, TypeError):
        reasons.add("backup_inventory_incomplete")
    try:
        reasons.update(_expert(db, store, lease, original_generation, preflight))
    except (Rejected, RuntimeError, OSError, ValueError, KeyError, TypeError):
        reasons.add("expert_public_inventory_incomplete")
    bracket()
    public_blockers = reasons - {"expert_private_source_retained"}
    reasons.add("expert_retirement_receipt_retained_by_contract")
    return JoinedObservation(not public_blockers, tuple(sorted(reasons)))
