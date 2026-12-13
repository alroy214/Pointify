"""Fenced curated placement/entitlement erasure for a closed demo coordinator."""
import re

from account_erasure import Phase, Rejected
from firestore_server import STAMP, Timestamp
from vector_erasure_inventory import _query

BOARD = "expertPresetBoard"
ENTITLEMENTS = "expertPresetEntitlements"
REGISTRY = "expertPresetRegistry"
_SLOTS = tuple(f"b{i:02d}" for i in range(1, 11))
_OWNER = re.compile(r"[A-Za-z0-9_-]{1,128}")
_ASSET = re.compile(r"[a-f0-9]{64}")


def _placement(data):
    return (data.keys() == {"ownerUid", "assetId", "status", "updatedAt"}
            and type(data["ownerUid"]) is str and _OWNER.fullmatch(data["ownerUid"])
            and type(data["assetId"]) is str and _ASSET.fullmatch(data["assetId"])
            and data["status"] in ("published", "hidden")
            and type(data["updatedAt"]) is Timestamp and STAMP.fullmatch(data["updatedAt"].value))


def visit_curated(worker, lease, *, remove):
    phase = Phase.PROFILE_HANDLES if remove else Phase.VERIFY
    if (lease.progress.phase is not phase or lease.progress.cursor is not None
            or not worker._fence(lease)):
        raise Rejected("fixture curated scope is not fenced")
    db, store, uid = worker.db, worker.store, lease.owner_uid
    entitlement = (ENTITLEMENTS, uid)
    slots = tuple((BOARD, slot) for slot in _SLOTS)

    def inspect(tx):
        if (store.assert_current_in_transaction(tx, lease) != worker.generation
                or worker._writer(lease) is not True):
            raise Rejected("fixture curated generation changed")
        names = tuple(path for path, _ in _query(db, tx, BOARD, limit=11, fields=("__name__",)))
        if any(path not in slots for path in names):
            raise Rejected("unknown curated placement")
        rows = db.read(tx, entitlement, *slots)
        account, *placements = rows
        if account is not None and (account.fields.keys() != {"enabled", "slot"}
                                    or type(account.fields["enabled"]) is not bool
                                    or account.fields["slot"] not in _SLOTS
                                    or not STAMP.fullmatch(account.version)):
            raise Rejected("unknown curated entitlement")
        owners = [(path, row) for path, row in zip(slots, placements, strict=True) if row is not None]
        if (tuple(path for path, _ in owners) != names
                or any(not _placement(row.fields) or not STAMP.fullmatch(row.version) for _, row in owners)):
            raise Rejected("unknown curated placement schema")
        targets = tuple((path, row.version) for path, row in owners if row.fields["ownerUid"] == uid)
        if account is not None:
            targets += ((entitlement, account.version),)
        return targets

    snapshot = db.transact(lambda tx: (inspect(tx), []), read_only=True)
    # Admin child enumeration cannot be part of the transaction. Same fixture
    # exclusive writer must stay fenced across enumeration and commit.
    # Check even missing canonical slots and entitlement: orphan descendants block.
    for path in (entitlement, *slots):
        value = db.request("POST", "/" + "/".join(path) + ":listCollectionIds", {"pageSize": 1})
        if (type(value) is not dict or value.get("collectionIds", []) != [] or value.get("nextPageToken")):
            raise Rejected("curated descendants require inventory")
    if not worker._fence(lease):
        raise Rejected("curated writer fence changed")
    if not remove:
        return not snapshot

    def apply(tx):
        if inspect(tx) != snapshot:
            raise Rejected("curated placement/entitlement changed")
        return len(snapshot), [
            {"delete": db.path(path), "currentDocument": {"updateTime": version}}
            for path, version in snapshot
        ]

    return db.transact(apply)
