"""Disposable VERIFY evidence handoff; no authority to advance into or call Auth."""
from hashlib import sha256
from hmac import compare_digest
import re

from account_erasure import Rejected
from erasure_store import _RECEIPT_SECONDS, _job_key
from expert_retirement_sequence_demo import _PENDING
from firestore_server import STAMP
from joined_terminal_guard_expiry_demo import _matches,expiry_body,expiry_path
from joined_terminal_lineage_demo import (
    _check_no_lineage_descendants, _context, _manifest_rows, _paths_for, _terminal_receipt,
    capture_known_scope_manifest,
)

_DOMAIN = "pointify-demo-terminal-verify-handoff-v1:"
_FIELDS = {"schema", "operation", "generation", "versionDigest", "expiresAt"}
_HEX = re.compile(r"[a-f0-9]{64}")


def _path(key):
    return _PENDING,sha256((_DOMAIN+key).encode()).hexdigest()


def _fingerprint(key,generation,versions):
    return sha256(("\n".join((_DOMAIN,key,str(generation),*versions))).encode("ascii")).hexdigest()


def _valid(row,key,generation):
    data=row.fields
    return (data.keys()==_FIELDS and type(data["schema"]) is int and data["schema"]==1
            and data["operation"]==key and type(data["generation"]) is int and data["generation"]==generation
            and type(data["versionDigest"]) is str and _HEX.fullmatch(data["versionDigest"]) is not None
            and type(data["expiresAt"]) is int and STAMP.fullmatch(row.version))


def prepare_known_scope_handoff(worker,lease):
    """Persist a verifier-bound digest without advancing the still-incomplete coordinator."""
    manifest=capture_known_scope_manifest(worker,lease)
    db,store=worker.db,worker.store
    path=_path(manifest.key)
    _check_no_lineage_descendants(db,(*_paths_for(manifest.key),path))
    if not worker._fence(lease):
        raise Rejected("known-scope writer fence unavailable")
    digest=_fingerprint(manifest.key,manifest.generation,manifest.versions)

    def apply(tx):
        if (store.assert_current_in_transaction(tx,lease)!=manifest.generation
                or worker._writer(lease) is not True
                or _manifest_rows(db,tx,manifest.key,manifest.generation)!=manifest.versions):
            raise Rejected("VERIFY evidence changed")
        current,=db.read(tx,path)
        now=store._now()
        if current is not None:
            if (not _valid(current,manifest.key,manifest.generation)
                    or not compare_digest(current.fields["versionDigest"],digest)):
                raise Rejected("conflicting durable handoff")
            if now < current.fields["expiresAt"] <= now+_RECEIPT_SECONDS:
                return "handoff_already_prepared",[]
        body={"schema":1,"operation":manifest.key,"generation":manifest.generation,
              "versionDigest":digest,"expiresAt":now+_RECEIPT_SECONDS}
        write=(db.write(path,body,exists=False) if current is None
               else db.write(path,body,version=current.version))
        return "handoff_prepared",[write]

    return db.transact(apply)


def resume_known_scope_terminal(store,uid,*,expected_generation,absent_synthetic):
    """Read digest after restart; atomically retire exact evidence and the checkpoint."""
    _context(store,uid)
    if type(expected_generation) is not int or expected_generation < 1 or not callable(absent_synthetic):
        raise Rejected("independent terminal authority unavailable")
    db,key=store._db,_job_key(uid)
    path=_path(key)
    paths=_paths_for(key)
    expiry=expiry_path(key)

    def inspect(tx):
        until=_terminal_receipt(store,uid,key,expected_generation,absent_synthetic,tx)
        row,marker=db.read(tx,path,expiry)
        versions=_manifest_rows(db,tx,key,expected_generation)
        if row is None:
            if versions or not _matches(marker,key,expected_generation,until):
                raise Rejected("durable handoff missing or expiry binding unavailable")
            return None,(),until
        if (marker is not None or not _valid(row,key,expected_generation)
                or not 0 < row.fields["expiresAt"]-store._now() <= _RECEIPT_SECONDS
                or not versions
                or not compare_digest(row.fields["versionDigest"],_fingerprint(key,expected_generation,versions))):
            raise Rejected("durable handoff stale or invalid")
        return row.version,versions,until

    captured=db.transact(lambda tx:(inspect(tx),[]),read_only=True)
    _check_no_lineage_descendants(db,(*paths,path,expiry))

    def apply(tx):
        if inspect(tx)!=captured:
            raise Rejected("handoff or evidence changed")
        checkpoint,versions,until=captured
        if checkpoint is None:
            return "terminal_lineage_already_absent",[]
        writes=[
            {"delete":db.path(p),"currentDocument":{"updateTime":v}}
            for p,v in zip((*paths,path),(*versions,checkpoint),strict=True)
        ]
        writes.append(db.write(expiry,expiry_body(key,expected_generation,until),exists=False))
        return "durable_terminal_lineage_retired",writes

    return db.transact(apply)
