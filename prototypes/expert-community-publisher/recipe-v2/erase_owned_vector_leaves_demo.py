"""Emulator-only ownership- and lease-fenced removal of known vector leaf roots."""
import os
import re

from account_erasure import PAGE_SIZE, Lease, Page, Phase, Rejected, Verification
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT
from firestore_server import STAMP, Timestamp
from vector_erasure_inventory import _DOC_META, _design, _query

_FIELDS = {"ownerUid", "slot", "title", "description", "category", "version",
           "pointer", "hasImage", "status", "rating", "createdAt", "updatedAt"}
_PTR_FIELDS = {"shape", "fill", "outline", "size", "stroke", "opacity", "x", "y"}
_SHAPES = ("Arrow", "ClassicArrow", "SlimArrow", "LinkHand", "TextBeam", "Dot", "Diamond",
           "Ring", "Cross", "Triangle", "ModernDex")


def _incomplete():
    raise Rejected("owned vector leaf inventory incomplete")


def _range(value, low, high):
    return type(value) in (int, float) and low <= value <= high


def _known_leaf(path, data, uid):
    if (data.keys() != _FIELDS or not _design(path, data) or data["ownerUid"] != uid
            or data["status"] not in ("draft", "hidden") or data["hasImage"] is not False
            or type(data["version"]) is not int or data["version"] != 1
            or type(data["rating"]) is not int or data["rating"] != 0
            or data["title"] != "Pointer " + data["slot"] or data["description"] != ""
            or data["category"] not in ("classic", "minimal", "dex", "creative", "other")
            or any(type(data[k]) is not Timestamp or not STAMP.fullmatch(data[k].value)
                   for k in ("createdAt", "updatedAt"))):
        return False
    pointer = data["pointer"]
    return (type(pointer) is dict and pointer.keys() == _PTR_FIELDS and pointer["shape"] in _SHAPES
            and all(type(pointer[k]) is int and -16777216 <= pointer[k] <= -1 for k in ("fill", "outline"))
            and _range(pointer["size"], 16, 64) and _range(pointer["stroke"], 0, 4)
            and _range(pointer["opacity"], .1, 1)
            and all(_range(pointer[k], 0, .9900000095367432) for k in ("x", "y")))


class OwnedVectorLeafDemo:
    """No live path and no default writer attestation or generation lookup."""

    def __init__(self, store, *, lookup_generation, writes_quiesced):
        if (type(store) is not FirestoreErasureStore or store._demo is not True
                or not callable(lookup_generation) or not callable(writes_quiesced)):
            _incomplete()
        self._store, self._db = store, store._db
        self._lookup_generation, self._writes_quiesced = lookup_generation, writes_quiesced
        self._loopback_only()

    def _loopback_only(self):
        host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
        if (not re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host)
                or self._db.url != f"http://{host}/v1/projects/{_DEMO_PROJECT}/databases/(default)/documents"):
            _incomplete()

    def erase_page(self, lease, *, cursor=None, limit=PAGE_SIZE):
        if type(limit) is not int or not 10 <= limit <= PAGE_SIZE:
            _incomplete()
        return self._visit(lease, Phase.OWN_VECTORS, cursor, delete=True)

    def verify_absence(self, lease):
        return self._visit(lease, Phase.VERIFY, None, delete=False)

    def _visit(self, lease, phase, cursor, *, delete):
        self._loopback_only()
        if type(lease) is not Lease or lease.progress.phase is not phase or cursor is not None:
            _incomplete()
        db, store = self._db, self._store
        uid = lease.owner_uid
        generation = db.transact(
            lambda tx: (store.assert_current_in_transaction(tx, lease), []), read_only=True,
        )
        observed = self._lookup_generation(uid)
        if type(observed) is not int or observed != generation or self._writes_quiesced(lease) is not True:
            _incomplete()
        paths = tuple(("designs", f"{uid}_{slot}") for slot in range(1, 11))
        for path in paths:
            # Firestore listCollectionIds is strong but outside the transaction.
            # Check even a missing root so a legacy orphan cannot be overlooked.
            result = db.request("POST", "/" + "/".join(path) + ":listCollectionIds", {"pageSize": 1})
            if (type(result) is not dict or result.get("collectionIds", []) != []
                    or result.get("nextPageToken")):
                _incomplete()

        def work(tx):
            if store.assert_current_in_transaction(tx, lease) != generation:
                _incomplete()
            reverse = dict(_query(db, tx, "designs", limit=11, fields=_DOC_META, ownership=("ownerUid", uid)))
            rows = db.read(tx, *paths)
            owned = {path: row for path, row in zip(paths, rows, strict=True) if row}
            if reverse.keys() != owned.keys() or any(
                    not _known_leaf(path, row.fields, uid) or not STAMP.fullmatch(row.version)
                    for path, row in owned.items()):
                _incomplete()
            examined = Page(None, len(owned))
            if not delete:
                return Verification(examined, bool(owned)), []
            return examined, [{"delete": db.path(path), "currentDocument": {"updateTime": row.version}}
                              for path, row in owned.items()]

        return db.transact(work, read_only=not delete)
