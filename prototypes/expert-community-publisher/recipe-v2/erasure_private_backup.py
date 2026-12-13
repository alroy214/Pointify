"""Erase only the provably owned Preview Firestore cloud-backup leaf."""
from urllib.parse import urlencode

from account_erasure import PAGE_SIZE, Lease, Page, Phase, Rejected, Verification
from firestore_server import STAMP

_ROOT = "pointifyPrivateBackups"
_COLLECTION = "snapshots"
_LEAF = "current"
_METADATA = ("schema", "revision", "updatedAt")


def _unavailable():
    raise Rejected("private backup cleanup unavailable")


def _ids(db, path):
    # REST listCollectionIds supports strong consistency, but no transaction.
    response = db.request("POST", "/" + "/".join(path) + ":listCollectionIds", {"pageSize": 2})
    if type(response) is not dict or response.get("nextPageToken"):
        _unavailable()
    names = response.get("collectionIds", [])
    if type(names) is not list or len(names) > 2 or any(type(name) is not str for name in names):
        _unavailable()
    return set(names)


def _parent_exists(db, tx, parent):
    name = db.path(parent)
    rows = db.request("POST", ":batchGet", {
        "documents": [name], "transaction": tx, "mask": {"fieldPaths": ["schema"]},
    })
    if type(rows) is not list or len(rows) != 1:
        _unavailable()
    only = rows[0]
    if only.get("missing") == name:
        return False
    if only.get("found", {}).get("name") == name:
        return True
    _unavailable()


def _shape(db, parent):
    # Read-only orphan detection. ListDocuments can show a missing document
    # with nested live data, while a normal query would skip such a document.
    route = "/" + "/".join((*parent, _COLLECTION))
    query = [("pageSize", 2), ("showMissing", "true"), ("mask.fieldPaths", "schema")]
    response = db.request("GET", route + "?" + urlencode(query))
    if type(response) is not dict or response.get("nextPageToken"):
        _unavailable()
    records = response.get("documents", [])
    if type(records) is not list or len(records) > 1:
        _unavailable()
    if not records:
        return None
    row = records[0]
    name, version = row.get("name"), row.get("updateTime")
    if name != db.path((*parent, _COLLECTION, _LEAF)) or type(version) is not str or not STAMP.fullmatch(version):
        _unavailable()
    return (name, version)


def _canonical_record(db, tx, parent, shape):
    # Reconfirm in the same transaction as the lease and the deletion. Keep
    # projection to metadata: exported backup document bytes are never read.
    route = "/" + "/".join(parent) + ":runQuery"
    query = {"from": [{"collectionId": _COLLECTION}], "limit": 2,
             "select": {"fields": [{"fieldPath": name} for name in _METADATA]}}
    response = db.request("POST", route, {"structuredQuery": query, "transaction": tx})
    if type(response) is not list:
        _unavailable()
    records = [row["document"] for row in response if "document" in row]
    if len(records) > 1:
        _unavailable()
    if not records:
        if shape is not None:
            _unavailable()
        return None
    row = records[0]
    version, fields = row.get("updateTime"), row.get("fields")
    if (shape is None or (row.get("name"), version) != shape
            or type(version) is not str or not STAMP.fullmatch(version) or type(fields) is not dict):
        _unavailable()
    try:
        schema = fields["schema"]["integerValue"]
        revision = fields["revision"]["integerValue"]
        updated = fields["updatedAt"]["timestampValue"]
        if int(schema) != 1 or int(revision) < 1 or not STAMP.fullmatch(updated):
            _unavailable()
    except (KeyError, TypeError, ValueError):
        _unavailable()
    return row

class PrivateBackupErasure:
    """A bounded stage leaf only; not a router, fence deployer or finalization worker.

    Both injected checks are internal callbacks, never request-body inputs.
    `lookup_generation(uid)` must look up the current Auth record creation
    timestamp in exact Preview and return its millis. `writes_quiesced(lease)`
    must attest the effective old/new backup Rules fence AND all trusted writer
    paths; no live attestor or Auth adapter is provided here.
    """

    def __init__(self, store, *, lookup_generation, writes_quiesced):
        if not callable(lookup_generation) or not callable(writes_quiesced):
            _unavailable()
        self._store, self._db = store, store._db
        self._lookup_generation, self._writes_quiesced = lookup_generation, writes_quiesced

    def erase_page(self, lease, *, cursor=None, limit=PAGE_SIZE):
        if type(limit) is not int or not 1 <= limit <= PAGE_SIZE:
            _unavailable()
        return self._visit(lease, Phase.PRIVATE_BACKUP, cursor, delete=True)

    def verify_absence(self, lease):
        return self._visit(lease, Phase.VERIFY, None, delete=False)

    def _visit(self, lease, phase, cursor, *, delete):
        if type(lease) is not Lease or lease.progress.phase is not phase or cursor is not None:
            _unavailable()
        db, store = self._db, self._store
        generation = db.transact(
            lambda tx: (store.assert_current_in_transaction(tx, lease), []), read_only=True,
        )
        observed = self._lookup_generation(lease.owner_uid)
        if type(observed) is not int or observed != generation or self._writes_quiesced(lease) is not True:
            _unavailable()
        parent = (_ROOT, lease.owner_uid)
        leaf = (*parent, _COLLECTION, _LEAF)
        if _ids(db, parent) - {_COLLECTION} or _ids(db, leaf):
            _unavailable()

        shape = _shape(db, parent)

        def plan(tx):
            if store.assert_current_in_transaction(tx, lease) != generation or _parent_exists(db, tx, parent):
                _unavailable()
            row = _canonical_record(db, tx, parent, shape)
            observed = row is not None
            page = Page(None, int(observed))
            if not delete:
                return Verification(page, observed), []
            if not observed:
                return page, []
            return page, [{"delete": row["name"], "currentDocument": {"updateTime": row["updateTime"]}}]

        return db.transact(plan, read_only=not delete)
