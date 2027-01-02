"""Review-only Preview server path for exact same-slot Regular content replacement."""
from dataclasses import dataclass
from hashlib import sha256

from firestore_server import Timestamp
from firebase_gallery_vector import Unavailable
from regular_commit_prepare import _digests
from regular_final_contract import _hex, _verified_media, _version

HEADS = "regularGalleryReplacementHeads"
OPERATIONS = "regularGalleryReplacementOperations"
WAKE = "regularGalleryReplacementInvalidations"


class ReplacementConflict(Unavailable):
    """Authenticated row no longer matches exact last confirmed server revision."""


@dataclass(frozen=True)
class ReplacementResult:
    state: str
    stable_id: str
    operation_id: str


def current_replacement(db, tx, stable, work, source_version, profile):
    """Resolve only immutable replacement bound to exact current artwork and live stable owner."""
    from regular_firestore_contract import _canonical_instant
    head, = db.read(tx, (HEADS, stable), require_complete=True)
    if head is None:
        return None
    h = head.fields
    nonce, when = h.get("operationId"), h.get("committedAt")
    if (not _hex(nonce) or type(when) is not Timestamp or not _version(head.version)
            or _canonical_instant(when.value) != _canonical_instant(head.version)
            or _canonical_instant(head.version) > _canonical_instant(source_version)
            or h != {"schema": 1, "stableId": stable, "operationId": nonce, "committedAt": when}):
        raise Unavailable()
    if getattr(db, "creator_guest_dependencies", None) is not None:
        from creator_guest_transport_scope import guest_dependencies
        guest = guest_dependencies(db, tx)
        specs = guest.claim_replacement(stable, work, nonce, head.version, when)
        guest.confirm_replacement(stable, db.read_creator_guest_witnesses(tx, specs))
    row, = db.read(tx, (OPERATIONS, nonce), require_complete=True)
    if row is None or row.version != head.version:
        raise Unavailable()
    data = row.fields
    keys = set(h) | {"incarnation", "generation", "previousVersion", "profile", "profileSha256",
                     "png", "pngSha256", "pixelSha256"}
    if (set(data) != keys or any(data[k] != h[k] for k in h)
            or data["incarnation"] != work.incarnation or data["generation"] != work.auth_generation
            or not _version(data["previousVersion"])
            or _canonical_instant(data["previousVersion"]) >= _canonical_instant(head.version)
            or data["profile"] != profile or sha256(profile).hexdigest() != data["profileSha256"]
            or not _hex(data["pngSha256"]) or not _hex(data["pixelSha256"])):
        raise Unavailable()
    _verified_media(data["png"], data["pngSha256"], data["pixelSha256"])
    return data


def _write_stamp(db, target, values, name, **precondition):
    write = db.write(target, values, **precondition)
    write["updateTransforms"] = [{"fieldPath": name, "setToServerValue": "REQUEST_TIME"}]
    return write


def replace_regular_content(db, actor, *, slot, incarnation_hint, expected_revision, request_id,
                            pointer, render_png, apply=False):
    from regular_firestore_contract import (
        VerifiedRegularOwner, _canonical_instant, _canonical_regular_profile, _opaque,
        _regular_owner_visibility, _regular_visibility_writes,
    )
    if (type(actor) is not VerifiedRegularOwner or type(apply) is not bool or not _version(expected_revision) or not _hex(request_id)
            or type(pointer) is not dict or not callable(render_png)):
        raise ReplacementConflict()
    # Explicit owner update only changes the pointer fields, not title, timestamps, slot or owner.
    if set(pointer) != {"shape", "fill", "outline", "size", "stroke", "opacity", "x", "y"}:
        raise ReplacementConflict()
    design = ("designs", f"{actor.uid}_{slot}")

    def observe(tx):
        visible, _, actual_version = _regular_owner_visibility(
            db, tx, actor, slot=slot, incarnation_hint=incarnation_hint, enabled=True,
        )
        if visible["visibility"] != "current":
            raise ReplacementConflict()
        stable = visible["stableId"]
        record, head = db.read(tx, design, (HEADS, stable), require_complete=True)
        if record is None or record.version != actual_version:
            raise ReplacementConflict()
        candidate = record.fields | {"pointer": dict(pointer)}
        profile = _canonical_regular_profile(candidate)
        profile_sha = sha256(profile).hexdigest()
        operation = _opaque("pointify-regular-replacement-v1", stable, expected_revision, request_id, profile_sha)
        earlier, binding = db.read(
            tx, (OPERATIONS, operation),
            ("regularGalleryStableSlots", _opaque("pointify-regular-private-slot-v1", design[1])),
            require_complete=True,
        )
        if binding is None or binding.fields.get("stableId") != stable:
            raise ReplacementConflict()
        if earlier is not None:
            if (head is None or head.version != earlier.version
                    or head.fields.get("operationId") != operation
                    or visible.get("profileSha256") != profile_sha
                    or _canonical_instant(record.version) != _canonical_instant(earlier.version)):
                raise ReplacementConflict()
            return stable, record, head, binding, operation, profile, candidate, "already_applied"
        if actual_version != expected_revision:
            raise ReplacementConflict()
        state = "unchanged" if visible.get("profileSha256") == profile_sha else None
        return stable, record, head, binding, operation, profile, candidate, state

    before = db.transact(lambda tx: (observe(tx), []), read_only=True)
    stable, _, _, _, operation, profile, candidate, retry = before
    if retry is not None:
        return ReplacementResult(retry, stable, operation)
    png = render_png(candidate, trusted_revision=operation)
    digest, pixels = _digests(png)
    if not apply:
        return ReplacementResult("reviewed", stable, operation)

    def commit(tx):
        snapshot = observe(tx)
        if snapshot[7] is not None:
            return ReplacementResult(snapshot[7], stable, operation), []
        if snapshot != before:
            raise ReplacementConflict()
        _, record, head, binding, _, _, _, _ = snapshot
        fields = {"schema": 1, "stableId": stable, "operationId": operation}
        metadata = fields | {
            "incarnation": binding.fields["incarnation"], "generation": binding.fields["authGeneration"],
            "previousVersion": expected_revision, "profile": profile,
            "profileSha256": sha256(profile).hexdigest(), "png": png, "pngSha256": digest, "pixelSha256": pixels,
        }
        mutation = _write_stamp(db, design, {"pointer": pointer}, "updatedAt", version=record.version)
        mutation["updateMask"] = {"fieldPaths": ["pointer"]}
        head_condition = {"exists": False} if head is None else {"version": head.version}
        writes = [
            mutation,
            _write_stamp(db, (HEADS, stable), fields, "committedAt", **head_condition),
            _write_stamp(db, (OPERATIONS, operation), metadata, "committedAt", exists=False),
            _write_stamp(db, (WAKE, operation), fields, "committedAt", exists=False),
        ]
        writes += _regular_visibility_writes(db, tx, {
            "stableId": stable, "visibility": "current",
            "pngSha256": digest, "profileSha256": metadata["profileSha256"],
        })
        return ReplacementResult("applied", stable, operation), writes

    return db.transact(commit)


def prepare_replacement_delivery(db, tx, actor, *, slot, incarnation_hint, operation, enabled=False):
    """Use the actual committed row version; stale workers cannot enqueue an old update."""
    from regular_firestore_contract import _canonical_instant, _pending_regular_delivery, _regular_owner_visibility
    if enabled is not True or not _hex(operation):
        raise Unavailable()
    visible, _, actual_version = _regular_owner_visibility(
        db, tx, actor, slot=slot, incarnation_hint=incarnation_hint, enabled=True,
    )
    stable = visible["stableId"]
    head, wake = db.read(tx, (HEADS, stable), (WAKE, operation), require_complete=True)
    if (visible["visibility"] != "current" or head is None or wake is None
            or head.fields.get("operationId") != operation or wake.fields != head.fields
            or wake.version != head.version
            or _canonical_instant(head.version) != _canonical_instant(actual_version)):
        raise ReplacementConflict()
    return stable, _pending_regular_delivery(db, tx, stable, actual_version, "current")
