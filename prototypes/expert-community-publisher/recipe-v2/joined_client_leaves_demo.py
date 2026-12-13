"""Fenced bounded canonical client-authored leaves, disposable coordinator only."""
import re

from account_erasure import Phase, Rejected
from firestore_server import STAMP, Timestamp
from vector_erasure_inventory import _DOC_META, _EMOJI, _design, _query

_ID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_REASONS = {"spam", "abuse", "copyright", "unsafe_design", "other"}
_COLLECTIONS = ("blocks", "reactions", "reports")
# Fail closed for larger corpora; no false complete, and a finite scan/writes.
_MAX = 32


def _valid(data, collection):
    key = "updatedAt" if collection == "reactions" else "createdAt"
    if type(data.get(key)) is not Timestamp or not STAMP.fullmatch(data[key].value):
        return False
    if collection == "blocks":
        return data.keys() == {key}
    if collection == "reactions":
        return data.keys() == {"emoji", key} and type(data["emoji"]) is str and data["emoji"] in _EMOJI
    return (data.keys() == {"reason", "details", key} and type(data["reason"]) is str
            and data["reason"] in _REASONS and type(data["details"]) is str and len(data["details"]) <= 280)


def visit(worker, lease, *, remove):
    phase = Phase.PROFILE_HANDLES if remove else Phase.VERIFY
    if lease.progress.phase is not phase or lease.progress.cursor is not None or not worker._fence(lease):
        raise Rejected("client leaf scope is not fenced")
    db, store, uid = worker.db, worker.store, lease.owner_uid

    def inventory(tx):
        if store.assert_current_in_transaction(tx, lease) != worker.generation:
            raise Rejected("client leaf generation changed")
        wanted = []
        inbound = False
        for collection in _COLLECTIONS:
            rows = _query(db, tx, collection, group=True, limit=_MAX + 1, fields=("__name__",))
            if len(rows) > _MAX:
                raise Rejected("client leaf inventory exceeds closed fixture cap")
            for path, _ in rows:
                native = "profiles" if collection == "blocks" else "designs"
                if (len(path) != 4 or path[0] != native or path[2] != collection or not _ID.fullmatch(path[3])
                        or not re.fullmatch(r"[A-Za-z0-9_-]{1,131}", path[1])):
                    raise Rejected("unknown client leaf path")
                if collection == "blocks" and path[1] != uid and path[3] == uid:
                    inbound = True  # Other member's interaction; no consent/retention decision here.
                if (path[1] if collection == "blocks" else path[3]) == uid:
                    wanted.append(path)
        if len(wanted) > _MAX:
            raise Rejected("client leaf mutation exceeds closed fixture cap")
        return tuple(wanted), inbound

    snapshot = db.transact(lambda tx: (inventory(tx), []), read_only=True)
    paths, inbound = snapshot
    if not remove:
        return bool(not paths and not inbound)
    for path in paths:
        response = db.request("POST", "/" + "/".join(path) + ":listCollectionIds", {"pageSize": 1})
        if (type(response) is not dict or response.get("collectionIds", []) != [] or response.get("nextPageToken")):
            raise Rejected("client leaf descendants require inventory")
    if not worker._fence(lease):
        raise Rejected("client leaf writer fence changed")

    def apply(tx):
        if inventory(tx) != snapshot:
            raise Rejected("client leaf membership changed")
        records = db.read(tx, *paths) if paths else []
        parents = tuple(dict.fromkeys(path[:2] for path in paths if path[0] == "designs"))
        designs = db.read(tx, *parents, mask=_DOC_META) if parents else []
        if any(row is None or not _design(path, row.fields) for path, row in zip(parents, designs, strict=True)):
            raise Rejected("unknown client leaf parent")
        for path, row in zip(paths, records, strict=True):
            if row is None or not STAMP.fullmatch(row.version) or not _valid(row.fields, path[2]):
                raise Rejected("unknown client leaf data")
        return len(paths), [
            {"delete": db.path(path), "currentDocument": {"updateTime": row.version}}
            for path, row in zip(paths, records, strict=True)
        ]

    return db.transact(apply)
