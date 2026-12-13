"""Exact-shaped, closed-world fixture profile/handle retirement. Never mount."""
import os
import re

from account_erasure import Lease, Page, Phase, Rejected
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT
from erase_owned_vector_leaves_demo import _PTR_FIELDS, _SHAPES, _range
from firestore_server import Firestore, STAMP, Timestamp
from vector_erasure_inventory import _HANDLE, _query
from vector_star_orphan_census import _child_present

_UID = re.compile(r"closed_erasure_[a-f0-9]{32}")
_JOINED_UID = re.compile(r"fixture_[a-f0-9]{32}")


_PROFILE_FIELDS = {"displayName", "handle", "doodle", "avatarPointer", "updatedAt"}


def _canonical_profile(fields, handle):
    if (set(fields) not in (_PROFILE_FIELDS, _PROFILE_FIELDS | {"backgroundIndex"})
            or fields["handle"] != handle or fields["displayName"] != handle):
        return False
    bg, doodle, at, avatar = (fields.get("backgroundIndex", 0), fields["doodle"],
                             fields["updatedAt"], fields["avatarPointer"])
    if (type(bg) is not int or not 0 <= bg < 8 or type(doodle) is not int or not 0 <= doodle < 24
            or type(at) is not Timestamp or not STAMP.fullmatch(at.value)):
        return False
    return avatar is None or (
        type(avatar) is dict and avatar.keys() == _PTR_FIELDS and type(avatar["shape"]) is str
        and avatar["shape"] in _SHAPES
        and all(type(avatar[k]) is int and -16777216 <= avatar[k] <= -1 for k in ("fill", "outline"))
        and _range(avatar["size"], 16, 64) and _range(avatar["stroke"], 0, 4)
        and _range(avatar["opacity"], .1, 1)
        and all(_range(avatar[k], 0, .9900000095367432) for k in ("x", "y"))
    )


def erase_fixture_profile(store, lease, *, expected_handle, lookup_generation, fixture_fenced, joined_fixture=False):
    return _visit(store, lease, expected_handle, lookup_generation, fixture_fenced, delete=True, joined_fixture=joined_fixture)


def verify_fixture_profile_absent(store, lease, *, expected_handle, lookup_generation, fixture_fenced, joined_fixture=False):
    return _visit(store, lease, expected_handle, lookup_generation, fixture_fenced, delete=False, joined_fixture=joined_fixture).examined == 0


def _visit(store, lease, expected_handle, lookup_generation, fixture_fenced, *, delete, joined_fixture):
    """Known exact handle supplied by the isolated fixture, not by a request."""
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    endpoint = f"http://{host}/v1/projects/{_DEMO_PROJECT}/databases/(default)/documents"
    if (type(store) is not FirestoreErasureStore or store._demo is not True
            or type(store._db) is not Firestore or store._db.url != endpoint
            or not re.fullmatch(r"127\.0\.0\.1:[1-9][0-9]{0,4}", host)
            or type(lease) is not Lease or type(lease.owner_uid) is not str
            or not (_UID.fullmatch(lease.owner_uid) or joined_fixture is True and _JOINED_UID.fullmatch(lease.owner_uid))
            or lease.progress.phase is not (Phase.PROFILE_HANDLES if delete else Phase.VERIFY)
            or lease.progress.cursor is not None or lease.progress.blocked
            or type(expected_handle) is not str or not _HANDLE.fullmatch(expected_handle)):
        raise Rejected("unsupported fixture profile context")
    db, uid = store._db, lease.owner_uid
    profile, handle = ("profiles", uid), ("handles", expected_handle)
    generation = db.transact(lambda tx: (store.assert_current_in_transaction(tx, lease), []), read_only=True)
    if lookup_generation(uid) != generation or fixture_fenced(lease) is not True:
        raise Rejected("fixture owner/generation not pinned")
    # REST does not expose transactional child enumeration. This is only safe
    # inside the exclusive synthetic writer fence and repeats on every replay.
    if _child_present(db, profile) or _child_present(db, handle):
        raise Rejected("profile or handle descendant unsupported")

    def inspect(tx):
        if store.assert_current_in_transaction(tx, lease) != generation or lookup_generation(uid) != generation:
            raise Rejected("generation changed")
        p, h = db.read(tx, profile, handle)
        claims = _query(db, tx, "handles", limit=2, fields=("uid",), ownership=("uid", uid))
        handle_uses = _query(db, tx, "profiles", limit=2, fields=("handle",), ownership=("handle", expected_handle))
        display_uses = _query(db, tx, "profiles", limit=2, fields=("displayName",),
                              ownership=("displayName", expected_handle))
        if p is None and h is None and not any((claims, handle_uses, display_uses)):
            return Page(None, 0), []
        if (p is None or h is None or not _canonical_profile(p.fields, expected_handle)
                or h.fields != {"uid": uid} or claims != [(handle, {"uid": uid})]
                or handle_uses != [(profile, {"handle": expected_handle})]
                or display_uses != [(profile, {"displayName": expected_handle})]
                or any(type(row.version) is not str or not STAMP.fullmatch(row.version) for row in (p, h))):
            raise Rejected("profile/handle ownership or schema incomplete")
        if not delete:
            return Page(None, 2), []
        return Page(None, 2), [
            {"delete": db.path(path), "currentDocument": {"updateTime": row.version}}
            for path, row in ((profile, p), (handle, h))
        ]

    return db.transact(inspect, read_only=not delete)
