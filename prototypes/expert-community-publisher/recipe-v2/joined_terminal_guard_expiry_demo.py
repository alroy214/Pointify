"""Retire owner-linked terminal guard paths after retention in a closed fixture."""
from hashlib import sha256
from hmac import compare_digest

from account_erasure import Rejected
from erasure_store import _JOB, _job_key, _paths
from expert_retirement_sequence_demo import _PENDING
from firestore_server import STAMP
from joined_terminal_lineage_demo import _check_no_lineage_descendants, _context, _manifest_rows, _paths_for

_DOMAIN="pointify-demo-terminal-guard-expiry-v1:"
_FIELDS={"schema","binding","expiresAt"}


def expiry_path(key):
    return _PENDING,sha256((_DOMAIN+key).encode()).hexdigest()


def expiry_body(key,generation,until):
    # Pseudonymous, not anonymous. Binds the same scope without storing the
    # original UID, raw Auth generation, media IDs or verification versions.
    binding=sha256(f"{_DOMAIN}\n{key}\n{generation}\n{until}".encode("ascii")).hexdigest()
    return {"schema":1,"binding":binding,"expiresAt":until}


def _matches(row,key,generation,until):
    return (row is not None and row.fields.keys()==_FIELDS and type(row.fields["schema"]) is int
            and row.fields["schema"]==1 and type(row.fields["expiresAt"]) is int
            and row.fields["expiresAt"]==until and type(row.fields["binding"]) is str
            and row.fields["binding"].isascii()
            and compare_digest(row.fields["binding"],expiry_body(key,generation,until)["binding"])
            and STAMP.fullmatch(row.version))


def purge_expired_known_scope_guard(store,uid,*,expected_generation,absent_synthetic):
    """After retention and absence, CAS-purge receipt, both holds and expiry evidence."""
    from joined_durable_terminal_handoff_demo import _path
    _context(store,uid)
    if type(expected_generation) is not int or expected_generation<1 or not callable(absent_synthetic):
        raise Rejected("verified original generation required")
    db,key=store._db,_job_key(uid)
    parents=((_JOB,key),*_paths(uid),expiry_path(key))
    forbidden=(*_paths_for(key),_path(key))

    def inspect(tx):
        if absent_synthetic(uid,expected_generation) is not True:
            raise Rejected("independent synthetic Auth absence unavailable")
        if _manifest_rows(db,tx,key,expected_generation) or db.read(tx,_path(key))[0] is not None:
            raise Rejected("terminal lineage still present")
        rows=db.read(tx,*parents)
        if all(row is None for row in rows):
            return ()
        receipt,vector,expert,expiry=rows
        if (any(row is None or not STAMP.fullmatch(row.version) for row in rows)
                or receipt.fields.keys()!={"state","expiresAt"} or receipt.fields["state"]!="complete"):
            raise Rejected("terminal guard state is incomplete")
        until=receipt.fields["expiresAt"]
        if type(until) is not int or until<=0 or store._now()<until:
            raise Rejected("terminal retention still in effect")
        hold={"state":"erasing","operation":key,"expiresAt":until}
        if vector.fields!=hold or expert.fields!=hold or not _matches(expiry,key,expected_generation,until):
            raise Rejected("terminal guard binding changed")
        return tuple(row.version for row in rows)

    versions=db.transact(lambda tx:(inspect(tx),[]),read_only=True)
    _check_no_lineage_descendants(db,(*parents,*forbidden))

    def apply(tx):
        if inspect(tx)!=versions:
            raise Rejected("terminal proof changed before expiry commit")
        if not versions:
            # No status assertion without a receipt or trusted completion state.
            return "no_terminal_records",[]
        writes=[
            {"delete":db.path(path),"currentDocument":{"updateTime":version}}
            for path,version in zip(parents,versions,strict=True)
        ]
        return "expired_terminal_guards_purged",writes

    return db.transact(apply)
