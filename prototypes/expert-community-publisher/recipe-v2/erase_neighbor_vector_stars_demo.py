"""Demo-only paired removal of one author’s stars on other vector designs."""
import os
import re

from account_erasure import Lease, Page, Phase, Rejected
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT
from firestore_server import STAMP, Timestamp
from vector_erasure_inventory import _DOC_META, _design, _query

MAX_PAGE = 8
MAX_PARENT_STARS = 64
_UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_DESIGN_ID = re.compile(r"[A-Za-z0-9_-]{1,131}")
_RAW = "-0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_abcdefghijklmnopqrstuvwxyz"
_ENC = "0123456789:ABCDEFGHIJKLMNOPQRSTUVWXYZ_abcdefghijklmnopqrstuvwxyz"
_TO = str.maketrans(_RAW, _ENC)
_FROM = str.maketrans(_ENC, _RAW)


def _incomplete():
    raise Rejected("neighbor vector stars incomplete")


def _valid_path(path):
    return (len(path)==4 and path[0]=="designs" and path[2]=="stars"
            and _DESIGN_ID.fullmatch(path[1]) and _UID.fullmatch(path[3]))


def _cursor(path):
    return "stars-" + path[1].translate(_TO) + "-" + path[3].translate(_TO)


def _parse(cursor):
    if cursor is None:
        return None
    if type(cursor) is not str or not 1 <= len(cursor) <= 267:
        _incomplete()
    prefix, *parts = cursor.split("-")
    if prefix != "stars" or len(parts) != 2 or any(not p or any(c not in _ENC for c in p) for p in parts):
        _incomplete()
    path = ("designs", parts[0].translate(_FROM), "stars", parts[1].translate(_FROM))
    if not _valid_path(path) or _cursor(path) != cursor:
        _incomplete()
    return path


def _inventory(db, tx, after, limit):
    rows = _query(db, tx, "stars", group=True, limit=limit+1, fields=("__name__",), after=after)
    if any(not _valid_path(path) for path, _ in rows):
        _incomplete()
    return tuple(path for path, _ in rows)


def _star_names(db, tx, parent):
    query = {"from": [{"collectionId": "stars"}],
             "select": {"fields": [{"fieldPath": "__name__"}]}, "limit": MAX_PARENT_STARS+1}
    response = db.request("POST", "/" + "/".join(parent) + ":runQuery",
                          {"transaction": tx, "structuredQuery": query})
    names = set()
    for row in response:
        if "document" not in row:
            continue
        name = row["document"]["name"]
        uid = name.rsplit("/", 1)[-1]
        if not _UID.fullmatch(uid) or name != db.path((*parent, "stars", uid)) or uid in names:
            _incomplete()
        names.add(uid)
    if len(names) > MAX_PARENT_STARS:
        _incomplete()
    return names


class NeighborVectorStarsDemo:
    """Unwired, disposable emulator proof; does not compose an erasure stage."""

    def __init__(self, store, *, lookup_generation, writes_quiesced):
        if (type(store) is not FirestoreErasureStore or store._demo is not True
                or not callable(lookup_generation) or not callable(writes_quiesced)):
            _incomplete()
        self._store, self._db = store, store._db
        self._lookup_generation, self._writes_quiesced = lookup_generation, writes_quiesced
        self._loopback()

    def _loopback(self):
        host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
        if (not re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host)
                or self._db.url != f"http://{host}/v1/projects/{_DEMO_PROJECT}/databases/(default)/documents"):
            _incomplete()

    def erase_page(self, lease, *, cursor=None, limit=MAX_PAGE):
        self._loopback()
        if (type(lease) is not Lease or lease.progress.phase is not Phase.SOCIAL
                or lease.progress.cursor != cursor or type(limit) is not int or not 1 <= limit <= MAX_PAGE):
            _incomplete()
        after = _parse(cursor)
        db, store = self._db, self._store
        uid = lease.owner_uid

        def preflight(tx):
            current = store.assert_current_in_transaction(tx, lease)
            return (current, _inventory(db, tx, after, limit)), []

        generation, layout = db.transact(preflight, read_only=True)
        observed = self._lookup_generation(uid)
        if type(observed) is not int or observed != generation or self._writes_quiesced(lease) is not True:
            _incomplete()
        candidates = tuple(path for path in layout[:limit] if path[-1] == uid)
        for path in candidates:
            children = db.request("POST", "/" + "/".join(path) + ":listCollectionIds", {"pageSize": 1})
            if (type(children) is not dict or children.get("collectionIds", []) != []
                    or children.get("nextPageToken")):
                _incomplete()

        def work(tx):
            if store.assert_current_in_transaction(tx, lease) != generation or _inventory(db, tx, after, limit) != layout:
                _incomplete()
            parents = db.read(tx, *(p[:2] for p in candidates), mask=[*_DOC_META, "rating", "version", "hasImage"])
            stars = db.read(tx, *candidates)
            verified = []
            for path, parent, star in zip(candidates, parents, stars, strict=True):
                if (parent is None or not _design(path[:2], parent.fields)
                        or parent.fields["status"] not in ("published", "hidden")
                        or type(parent.fields.get("version")) is not int or parent.fields["version"] != 1
                        or parent.fields.get("hasImage") is not False
                        or star is None or star.fields.keys() != {"createdAt"}
                        or type(star.fields["createdAt"]) is not Timestamp
                        or not STAMP.fullmatch(star.fields["createdAt"].value)
                        or not STAMP.fullmatch(star.version) or not STAMP.fullmatch(parent.version)):
                    _incomplete()
                if parent.fields["ownerUid"] == uid:
                    # Own-design children belong to the independent descendant cleanup.
                    continue
                rating = parent.fields.get("rating")
                if type(rating) is not int or not 1 <= rating <= MAX_PARENT_STARS:
                    _incomplete()
                members = _star_names(db, tx, path[:2])
                if uid not in members or len(members) != rating:
                    _incomplete()
                verified.append((path, parent, star))
            progress = Page(_cursor(layout[limit-1]) if len(layout) > limit else None, min(len(layout), limit))
            writes = []
            for path, parent, star in verified:
                update = db.write(path[:2], {"rating": parent.fields["rating"] - 1}, version=parent.version)
                update["updateMask"] = {"fieldPaths": ["rating"]}
                writes.extend([update, {"delete": db.path(path), "currentDocument": {"updateTime": star.version}}])
            return progress, writes

        return db.transact(work)
