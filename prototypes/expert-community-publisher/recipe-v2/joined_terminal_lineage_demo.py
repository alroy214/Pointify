"""Closed emulator terminal CAS; does not authorize or invoke Auth removal."""
from dataclasses import dataclass
from hashlib import sha256
import os
import re

from account_erasure import Lease, Phase, Rejected
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT, _JOB, _RECEIPT_SECONDS, _job_key, _paths
from expert_atomic_retirement_demo import PIN_COLLECTION
from expert_retirement_receipt import COLLECTION
from expert_retirement_seal_demo import SEAL_COLLECTION
from expert_retirement_sequence_demo import _PENDING, _ELIGIBLE
from expert_slot_cleanup_demo import _STATE_DOMAIN, _state_path
from firestore_server import Firestore, STAMP


@dataclass(frozen=True,slots=True)
class TerminalLineageManifest:
    # Kept privately by the synthetic test caller, never an accepted wire format.
    key: str
    generation: int
    versions: tuple[str, ...]


def _paths_for(key):
    mailbox = sha256((_STATE_DOMAIN+key).encode()).hexdigest()
    return (
        (_PENDING,key),(PIN_COLLECTION,key),(COLLECTION,key),(SEAL_COLLECTION,key),
        (_ELIGIBLE,key),(_PENDING,mailbox),
    )


def _context(store, uid):
    host=os.getenv("FIRESTORE_EMULATOR_HOST","")
    if (type(store) is not FirestoreErasureStore or store._demo is not True
            or type(store._db) is not Firestore or type(uid) is not str
            or re.fullmatch(r"fixture_[a-f0-9]{32}",uid) is None
            or re.fullmatch(r"127\.0\.0\.1:[1-9][0-9]{0,4}",host) is None
            or store._db.url != f"http://{host}/v1/projects/{_DEMO_PROJECT}/databases/(default)/documents"):
        raise Rejected("local terminal test fixture required")


def _manifest_rows(db,tx,key,generation):
    paths=_paths_for(key)
    rows=db.read(tx,*paths)
    if all(row is None for row in rows):
        return ()
    if any(row is None or not STAMP.fullmatch(row.version)
           or row.fields.get("operation") != key or type(row.fields.get("generation")) is not int
           or row.fields["generation"] != generation for row in rows):
        raise Rejected("Expert terminal lineage changed or incomplete")
    return tuple(row.version for row in rows)


def capture_known_scope_manifest(worker,lease):
    """Require existing fresh independent VERIFY; preserves the coordinator's stop."""
    if type(lease) is not Lease:
        raise Rejected("exact pre-terminal VERIFY lease required")
    _context(worker.store,lease.owner_uid)
    if (lease.progress.phase is not Phase.VERIFY
            or lease.progress.cursor is not None or not worker._fence(lease)):
        raise Rejected("exact pre-terminal VERIFY lease required")

    def read(tx):
        if worker.store.assert_current_in_transaction(tx,lease) != worker.generation:
            raise Rejected("manifest generation changed")
        if _state_path(lease)!=_paths_for(lease.key)[-1]:
            raise Rejected("mailbox key no longer matches lineage")
        return _manifest_rows(worker.db,tx,lease.key,worker.generation), []

    prior=worker.db.transact(read,read_only=True)
    result=worker.verify_page(lease,None,25)
    if (result.associated_data_found is not True or not all(worker.last_verified[:2])
            or worker.last_verified[2].known_public_vector_backup_clear is not True
            or worker.last_verified[2].findings != ("expert_retirement_receipt_retained_by_contract",)
            or not all(value is True for value in (worker.last_client_leaves_clear,worker.last_curated_clear,
                                                    worker.last_quota_clear,worker.last_historical_clear))
            or not worker._fence(lease)
            or not prior or worker.db.transact(read,read_only=True)!=prior):
        raise Rejected("known-scope independent evidence unavailable")
    return TerminalLineageManifest(lease.key,worker.generation,prior)


def _terminal_context(store,uid,manifest,absent_synthetic):
    _context(store,uid)
    if (type(manifest) is not TerminalLineageManifest or manifest.key != _job_key(uid)
            or type(manifest.generation) is not int or manifest.generation < 1
            or type(manifest.versions) is not tuple or len(manifest.versions) != 6
            or any(type(version) is not str or not STAMP.fullmatch(version) for version in manifest.versions)
            or not callable(absent_synthetic)):
        raise Rejected("local terminal proof absent")


def _terminal_receipt(store,uid,key,generation,absent_synthetic,tx):
    if absent_synthetic(uid,generation) is not True:
        raise Rejected("original synthetic Auth absence not independently proven")
    db=store._db
    receipt,vector,expert=db.read(tx,(_JOB,key),*_paths(uid))
    if receipt is None or receipt.fields.keys() != {"state","expiresAt"} or receipt.fields["state"] != "complete":
        raise Rejected("terminal status not authoritatively recorded")
    until=receipt.fields["expiresAt"]
    if type(until) is not int or not 0 < until-store._now() <= _RECEIPT_SECONDS:
        raise Rejected("bounded terminal retention not in effect")
    markers={"state":"erasing","operation":key,"expiresAt":until}
    if vector is None or expert is None or vector.fields != markers or expert.fields != markers:
        raise Rejected("terminal write fence unavailable")
    return until


def _terminal_state(store,uid,manifest,absent_synthetic,tx):
    _terminal_receipt(store,uid,manifest.key,manifest.generation,absent_synthetic,tx)
    return _manifest_rows(store._db,tx,manifest.key,manifest.generation)


def _check_no_lineage_descendants(db, paths):
    # Child listing is not transactional; readers bracket it with the existing
    # trusted terminal fence. Unchecked real Admin writers still block rollout.
    for path in paths:
        result=db.request("POST","/"+"/".join(path)+":listCollectionIds",{"pageSize":1})
        if (type(result) is not dict or result.get("collectionIds", []) != [] or result.get("nextPageToken")):
            raise Rejected("terminal lineage descendants remain")


def retire_after_terminal(store,uid,manifest,*,absent_synthetic):
    """Remove six version-pinned linking records; never purges the replay fence."""
    _terminal_context(store,uid,manifest,absent_synthetic)
    db=store._db
    def read(tx):
        return _terminal_state(store,uid,manifest,absent_synthetic,tx), []
    versions=db.transact(read,read_only=True)
    paths=_paths_for(manifest.key)
    _check_no_lineage_descendants(db, paths)
    if not versions:
        if db.transact(read,read_only=True):
            raise Rejected("terminal lineage reappeared")
        return "lineage_already_absent"
    if versions != manifest.versions:
        raise Rejected("terminal lineage changed after independent VERIFY")

    def apply(tx):
        if _terminal_state(store,uid,manifest,absent_synthetic,tx)!=versions:
            raise Rejected("terminal lineage changed before commit")
        return "lineage_retired", [
            {"delete":db.path(path),"currentDocument":{"updateTime":version}}
            for path,version in zip(paths,versions,strict=True)
        ]
    return db.transact(apply)


def observe_terminal_absence(store,uid,manifest,*,absent_synthetic):
    """Independent re-read; a short-lived UID-keyed replay fence still remains."""
    _terminal_context(store,uid,manifest,absent_synthetic)
    db=store._db
    def read(tx):
        return _terminal_state(store,uid,manifest,absent_synthetic,tx),[]
    if db.transact(read,read_only=True):
        return False
    _check_no_lineage_descendants(db, _paths_for(manifest.key))
    return not db.transact(read,read_only=True)
