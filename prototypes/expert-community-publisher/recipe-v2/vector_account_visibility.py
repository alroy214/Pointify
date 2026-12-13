"""Trusted, reversible account hiding for the bounded vector Community slot schema."""
from hashlib import sha256
import re

from firestore_server import encode

_SLOT_COUNT = 10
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


def change_visibility(db, *, verified_uid, email_verified, hidden, expected_revision):
    """Run only with the UID derived from a verified, project-bound ID token.

    The caller supplies a desired state and optimistic revision, never an account ID.
    Returns state/revision only. No auth, deletion, backup, profile edits or uploads.
    """
    if (
        type(verified_uid) is not str or not _UID.fullmatch(verified_uid)
        or email_verified is not True
    ):
        raise PermissionError("verified account required")
    if type(hidden) is not bool or type(expected_revision) is not int or expected_revision < 0:
        raise ValueError("invalid visibility request")
    uid = verified_uid
    vector_gate = ("communityVectorAccountVisibility", uid)
    expert_gate = ("communityAccountVisibility", sha256(uid.encode("utf-8")).hexdigest())
    canonical = tuple(("designs", f"{uid}_{slot}") for slot in range(1, _SLOT_COUNT + 1))
    desired = "hidden" if hidden else "visible"

    def transact(txn):
        vector, expert, *designs = db.read(txn, vector_gate, expert_gate, *canonical)
        current = _state(vector)
        if current == "erasing" or _state(expert) != current:
            raise VisibilityUnavailable("inconsistent or unavailable account visibility")
        revision = vector.fields.get("revision") if vector else 0
        if type(revision) is not int or revision < 0 or (
            expert is not None and expert.fields.get("revision") != revision
        ):
            raise VisibilityUnavailable("inconsistent visibility revision")
        if expected_revision != revision:
            raise VisibilityUnavailable("account visibility was changed; refresh first")
        if current == desired:
            return {"state": current, "revision": revision}, []
        inventory = _owned_documents(db, txn, uid, canonical)
        if inventory != {
            db.path(path) for path, row in zip(canonical, designs) if row
        }:
            raise VisibilityUnavailable("canonical ownership inventory mismatch")
        writes = []
        for slot, (path, row) in enumerate(zip(canonical, designs), start=1):
            if not row:
                continue
            data = row.fields
            status = data.get("status")
            if data.get("ownerUid") != uid or data.get("slot") != str(slot) or status not in _SLOT_STATES:
                raise VisibilityUnavailable("unexpected canonical vector row")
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
        return next_state, writes

    return db.transact(transact)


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
        return True, [_patch(db, path, row, status="hidden")]

    return db.transact(transact)
