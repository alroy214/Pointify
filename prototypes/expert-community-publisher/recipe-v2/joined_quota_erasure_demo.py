"""Closed-emulator cleanup for the canonical Expert claims' per-account quota."""
from datetime import date
from hashlib import sha256
import re

from account_erasure import Phase, Rejected
from firestore_server import STAMP
from publication_limits import MAX_ACCOUNT_DAY
from vector_erasure_inventory import _query

ACCOUNT_QUOTA = "expertV2QuotaAccount"
AGGREGATE_QUOTA = "expertV2QuotaCommunity"
_KEY = re.compile(r"(\d{4}-\d\d-\d\d)-([a-f0-9]{64})", re.ASCII)
# An account-prefixed query is impossible with the actual day-first ID. A cap
# across the closed census is safe only by stopping, never returning partial success.
_CENSUS = 64


def visit_quota(worker, lease, *, remove):
    phase = Phase.PROFILE_HANDLES if remove else Phase.VERIFY
    if lease.progress.phase is not phase or lease.progress.cursor is not None or not worker._fence(lease):
        raise Rejected("quota fixture not fenced")
    db, store = worker.db, worker.store
    target = sha256(lease.owner_uid.encode()).hexdigest()

    def inspect(tx):
        if store.assert_current_in_transaction(tx, lease) != worker.generation or worker._writer(lease) is not True:
            raise Rejected("quota generation or writer changed")
        inventory = _query(db, tx, ACCOUNT_QUOTA, limit=_CENSUS + 1, fields=("__name__",))
        if len(inventory) > _CENSUS:
            raise Rejected("quota fixture census incomplete")
        paths = []
        for path, _ in inventory:
            match = _KEY.fullmatch(path[1]) if len(path) == 2 and path[0] == ACCOUNT_QUOTA else None
            if match is None:
                raise Rejected("unknown account quota key")
            try:
                if date.fromisoformat(match[1]).isoformat() != match[1]:
                    raise ValueError()
            except ValueError:
                raise Rejected("unknown account quota date") from None
            if match[2] == target:
                paths.append(path)
        rows = db.read(tx, *paths) if paths else []
        if any(row is None or row.fields.keys() != {"requests"} or type(row.fields["requests"]) is not int
               or not 0 <= row.fields["requests"] <= MAX_ACCOUNT_DAY or not STAMP.fullmatch(row.version)
               for row in rows):
            raise Rejected("unknown account quota schema")
        return tuple((path, row.version) for path, row in zip(paths, rows, strict=True))

    snapshot = db.transact(lambda tx: (inspect(tx), []), read_only=True)
    for path, _ in snapshot:
        result = db.request("POST", "/" + "/".join(path) + ":listCollectionIds", {"pageSize": 1})
        if (type(result) is not dict or result.get("collectionIds", []) != [] or result.get("nextPageToken")):
            raise Rejected("account quota descendants require inventory")
    if not worker._fence(lease):
        raise Rejected("quota writer fence changed")
    if not remove:
        return not snapshot

    def apply(tx):
        if inspect(tx) != snapshot:
            raise Rejected("account quota set/version changed")
        return len(snapshot), [
            {"delete": db.path(path), "currentDocument": {"updateTime": version}}
            for path, version in snapshot
        ]

    return db.transact(apply)
