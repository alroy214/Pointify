"""Trusted, reversible account hiding for the bounded vector Community slot schema."""
from hashlib import sha256
import re

from firestore_server import encode

_SLOT_COUNT = 10
MAX_REVISION = (1 << 63) - 1
_UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_STATES = {"visible", "hidden", "erasing"}
_SLOT_STATES = {"draft", "published", "hidden"}
_HOLD = "accountVisibilityHold"


class VisibilityUnavailable(Exception):
    """The trusted handler must report unavailable without returning private details."""


def _owned_documents(db, txn, uid, canonical):
    """Fail closed before writes on older noncanonical owner docs."""
    query = {
        "from": [{"collectionId": "designs"}],
        "where": {"fieldFilter": {
            "field": {"fieldPath": "ownerUid"}, "op": "EQUAL",
            "value": encode(uid),
        }},
        "select": {"fields": [{"fieldPath": "ownerUid"}]},
        "limit": _SLOT_COUNT + 1,
    }
    rows = db.request("POST", ":runQuery", {"structuredQuery": query, "transaction": txn})
    inventory = {row["document"]["name"] for row in rows if "document" in row}
    if not inventory <= {db.path(path) for path in canonical}:
        raise VisibilityUnavailable("legacy owner designs need migration")
    return inventory


def _state(row):
    value = row.fields.get("state") if row else "visible"
    if value not in _STATES:
        raise VisibilityUnavailable("unknown visibility state")
    return value


def _patch(db, path, row, *, status, hold=None):
    data = {"status": status}
    if hold is not None:
        data[_HOLD] = hold
    write = db.write(path, data, version=row.version)
    write["updateMask"] = {"fieldPaths": ["status", _HOLD]}
    return write


def _paired_state(vector, expert):
    current = _state(vector)
    if current == "erasing" or _state(expert) != current or (vector is None) != (expert is None):
        raise VisibilityUnavailable("inconsistent or unavailable account visibility")
    revision = vector.fields.get("revision") if vector else 0
    if type(revision) is not int or not 0 <= revision <= MAX_REVISION or (
        expert is not None and (type(expert.fields.get("revision")) is not int
                                or expert.fields["revision"] != revision)
    ):
        raise VisibilityUnavailable("inconsistent visibility revision")
    return current, revision


def _guard(db, txn, uid, require_ready):
    if require_ready is not None and require_ready(db, txn, uid) is not True:
        raise VisibilityUnavailable("expert attribution not proven")


def _inventory(db, txn, uid, canonical, designs, current, revision):
    inventory = _owned_documents(db, txn, uid, canonical)
    if inventory != {db.path(path) for path, row in zip(canonical, designs) if row}:
        raise VisibilityUnavailable("canonical ownership inventory mismatch")
    for slot, row in enumerate(designs, 1):
        if row is None:
            continue
        data = row.fields
        if data.get("ownerUid") != uid or data.get("slot") != str(slot) or data.get("status") not in _SLOT_STATES:
            raise VisibilityUnavailable("unexpected canonical vector row")
        if current == "hidden" and data["status"] == "published":
            raise VisibilityUnavailable("public vector row contradicts hidden marker")
        if _HOLD in data and (current != "hidden" or type(data[_HOLD]) is not int or data[_HOLD] != revision):
            raise VisibilityUnavailable("inconsistent prior visibility hold")


def read_visibility(db, *, verified_uid, email_verified, require_ready):
    if type(verified_uid) is not str or not _UID.fullmatch(verified_uid) or email_verified is not True:
        raise PermissionError("verified account required")
    if not callable(require_ready):
        raise VisibilityUnavailable("expert attribution not proven")
    gates = ("communityVectorAccountVisibility", verified_uid), (
        "communityAccountVisibility", sha256(verified_uid.encode("utf-8")).hexdigest(),
    )

    def transact(txn):
        _guard(db, txn, verified_uid, require_ready)
        canonical = tuple(("designs", f"{verified_uid}_{slot}") for slot in range(1, _SLOT_COUNT + 1))
        vector, expert, *designs = db.read(txn, *gates, *canonical)
        current, revision = _paired_state(vector, expert)
        _inventory(db, txn, verified_uid, canonical, designs, current, revision)
        return {"state": current, "revision": revision}, []

    return db.transact(transact, read_only=True)


def change_visibility(db, *, verified_uid, email_verified, hidden, expected_revision, require_ready=None):
    plan = _visibility_change_plan(db, verified_uid=verified_uid, email_verified=email_verified,
                                   hidden=hidden, expected_revision=expected_revision, require_ready=require_ready)
    return db.transact(plan)


_PREVIEW_PREFIX = "projects/pointify-community-preview/databases/(default)/documents"


def _same_tx_gallery_sync(db, txn, uid, *, hidden, slot=None):
    """Reversible account visibility changes never remove public identities.

    A specific explicitly suppressed held design is a terminal unpublish.
    All other account hide/restore changes only update the existing signal;
    public Rules must independently enforce the live visibility gate.
    """
    if getattr(db, "prefix", None) != _PREVIEW_PREFIX:
        return []
    from regular_firebase_direct import prepare_owner_regular_retirements, prepare_shared_signal_bump

    writes = []
    retired = 0
    if hidden and slot is not None:
        writes, retired = prepare_owner_regular_retirements(db, txn, uid, slots=(slot,))
    writes.extend(prepare_shared_signal_bump(db, txn, create_if_absent=(retired > 0)))
    return writes


def _visibility_change_plan(db, *, verified_uid, email_verified, hidden, expected_revision, require_ready=None):
    """Run only with the UID derived from a verified, project-bound ID token.

    The caller supplies a desired state and optimistic revision, never an account ID.
    Returns state/revision only. No auth, deletion, backup, profile edits or uploads.
    """
    if (
        type(verified_uid) is not str or not _UID.fullmatch(verified_uid)
        or email_verified is not True
    ):
        raise PermissionError("verified account required")
    if type(hidden) is not bool or type(expected_revision) is not int or not 0 <= expected_revision <= MAX_REVISION:
        raise ValueError("invalid visibility request")
    uid = verified_uid
    vector_gate = ("communityVectorAccountVisibility", uid)
    expert_gate = ("communityAccountVisibility", sha256(uid.encode("utf-8")).hexdigest())
    canonical = tuple(("designs", f"{uid}_{slot}") for slot in range(1, _SLOT_COUNT + 1))
    desired = "hidden" if hidden else "visible"

    def transact(txn):
        vector, expert, *designs = db.read(txn, vector_gate, expert_gate, *canonical)
        _guard(db, txn, uid, require_ready)
        current, revision = _paired_state(vector, expert)
        if expected_revision != revision:
            raise VisibilityUnavailable("account visibility was changed; refresh first")
        _inventory(db, txn, uid, canonical, designs, current, revision)
        if current == desired:
            return {"state": current, "revision": revision}, []
        if revision == MAX_REVISION:
            raise VisibilityUnavailable("visibility revision exhausted")
        writes = []
        for path, row in zip(canonical, designs):
            if not row:
                continue
            data = row.fields
            status = data.get("status")
            hold = data.get(_HOLD)
            if hidden:
                if _HOLD in data:
                    raise VisibilityUnavailable("unresolved previous visibility hold")
                if status == "published":
                    writes.append(_patch(db, path, row, status="hidden", hold=revision + 1))
            elif status == "published":
                raise VisibilityUnavailable("publication cannot coexist with hidden account")
            elif _HOLD in data:
                if type(hold) is not int or hold != revision:
                    raise VisibilityUnavailable("unexpected visibility hold")
                # Only our marked rows can restore, unless archived or removed during hiding.
                writes.append(_patch(db, path, row, status="published" if status == "hidden" else status))
        next_state = {"state": desired, "revision": revision + 1}
        for path, row in ((vector_gate, vector), (expert_gate, expert)):
            writes.append(db.write(
                path, next_state, version=row.version if row else None, exists=False if not row else None,
            ))
        writes.extend(_same_tx_gallery_sync(db, txn, uid, hidden=hidden))
        return next_state, writes

    return transact


def suppress_held_design(db, *, verified_uid, email_verified, slot):
    """While hidden, an explicitly unpublished row must not be restored later.

    Trusted handler only: no arbitrary public or client writes to the hold field.
    """
    if (
        type(verified_uid) is not str or not _UID.fullmatch(verified_uid)
        or email_verified is not True
    ):
        raise PermissionError("verified account required")
    if type(slot) is not int or not 1 <= slot <= _SLOT_COUNT:
        raise ValueError("invalid vector slot")
    gate = ("communityVectorAccountVisibility", verified_uid)
    path = ("designs", f"{verified_uid}_{slot}")

    def transact(txn):
        visibility, row = db.read(txn, gate, path)
        if _state(visibility) != "hidden":
            raise VisibilityUnavailable("no hidden account hold")
        if row is None:
            return False, []
        data = row.fields
        if data.get("ownerUid") != verified_uid or data.get("slot") != str(slot):
            raise VisibilityUnavailable("not owner slot")
        if data.get("status") != "hidden":
            return False, []
        if _HOLD not in data:
            return False, []
        if data[_HOLD] != visibility.fields.get("revision"):
            raise VisibilityUnavailable("unexpected visibility hold")
        writes = [_patch(db, path, row, status="hidden")]
        writes.extend(_same_tx_gallery_sync(db, txn, verified_uid, hidden=True, slot=slot))
        return True, writes

    return db.transact(transact)
