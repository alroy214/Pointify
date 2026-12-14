"""Trusted Firestore operation/lease store for future Preview erasure, no live mount."""
import os
import re
import secrets
import time
from dataclasses import dataclass, field
from hashlib import sha256

from account_erasure import (
    FRESH_SECONDS, LEASE_SECONDS, MAX_FAILURES, PHASES, PREVIEW, Lease, Phase, Progress, Rejected, start,
)
from erasure_identity import VerifiedErasureAuthentication
from firestore_server import encode

_JOB = "communityAccountErasureOperations"
_USER_RECEIPT = "communityAccountErasureClientReceipts"
_VECTOR = "communityVectorAccountVisibility"
_EXPERT = "communityAccountVisibility"
_HOLD = "accountVisibilityHold"
_RECEIPT_SECONDS = 7200
_DEMO_PROJECT = "demo-pointify-erasure"
_UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_HEX = re.compile(r"[a-f0-9]{64}")
_CURSOR = re.compile(r"[A-Za-z0-9_.:-]{1,512}")


@dataclass(frozen=True, slots=True)
class AcceptedErasure:
    # Only receipt should go to the originating app. Never serialize this object wholesale.
    operation: str = field(repr=False)
    receipt: str = field(repr=False)


def _fail():
    raise Rejected("account operation unavailable")


def _job_key(uid):
    if type(uid) is not str or not _UID.fullmatch(uid):
        _fail()
    return sha256(("pointify-preview-erasure:" + uid).encode("ascii")).hexdigest()


def _paths(uid):
    digest = sha256(uid.encode("ascii")).hexdigest()
    return (_VECTOR, uid), (_EXPERT, digest)


def _data(row):
    return row.fields if row else {}


def _doc_write(db, path, data, row=None):
    return db.write(path, data, version=row.version if row else None, exists=False if not row else None)


def _delete(db, path, row):
    return {"delete": db.path(path), "currentDocument": {"updateTime": row.version}}


def _progress(data):
    try:
        p = Progress(phase=Phase(data["phase"]), cursor=data.get("cursor"),
                     failures=data["failures"], not_before=data["notBefore"], blocked=data["blocked"])
    except (KeyError, TypeError, ValueError):
        _fail()
    if (type(p.failures) is not int or not 0 <= p.failures <= MAX_FAILURES
            or p.blocked is not (p.failures == MAX_FAILURES)
            or type(p.not_before) is not int or p.not_before < 0
            or (p.cursor is not None and (type(p.cursor) is not str or not _CURSOR.fullmatch(p.cursor)))
            or (p.phase in (Phase.FENCE, Phase.AUTH) and p.cursor is not None)):
        _fail()
    return p


def _progress_data(p):
    return {"phase": p.phase.value, "cursor": p.cursor, "failures": p.failures,
            "notBefore": p.not_before, "blocked": p.blocked}


def _transition(before, after, work_at):
    if not isinstance(after, Progress) or not isinstance(after.phase, Phase):
        _fail()
    _progress(_progress_data(after))
    if after.phase == before.phase:
        if (before.phase not in (Phase.FENCE, Phase.AUTH) and after.cursor is not None
                and (before.cursor is None or after.cursor > before.cursor)
                and after == Progress(phase=before.phase, cursor=after.cursor)):
            return
        failures = before.failures + 1
        if (after.cursor == before.cursor and after.failures == failures
                and after.not_before == work_at + min(300, 2 ** failures)):
            return
    elif (before.phase != Phase.AUTH and after.phase == PHASES[PHASES.index(before.phase) + 1]
            and after == Progress(phase=after.phase)):
        return
    _fail()


def _vector_fence(db, tx, uid):
    # Same ten-slot inventory contract as the reversible #155 transaction.
    canonical = tuple(("designs", f"{uid}_{slot}") for slot in range(1, 11))
    documents = db.read(tx, *canonical)
    query = {"from": [{"collectionId": "designs"}],
             "where": {"fieldFilter": {"field": {"fieldPath": "ownerUid"}, "op": "EQUAL", "value": encode(uid)}},
             "select": {"fields": [{"fieldPath": "ownerUid"}]}, "limit": 11}
    rows = db.request("POST", ":runQuery", {"structuredQuery": query, "transaction": tx})
    if {row["document"]["name"] for row in rows if "document" in row} != {
        db.path(path) for path, row in zip(canonical, documents, strict=True) if row
    }:
        _fail()
    writes = []
    for slot, (path, row) in enumerate(zip(canonical, documents, strict=True), 1):
        if row is None:
            continue
        data = _data(row)
        status = data.get("status")
        if data.get("ownerUid") != uid or data.get("slot") != str(slot) or status not in ("draft", "published", "hidden"):
            _fail()
        if status == "published" or _HOLD in data:
            w = _doc_write(db, path, {"status": "hidden" if status == "published" else status}, row)
            w["updateMask"] = {"fieldPaths": ["status", _HOLD]}
            writes.append(w)
    return writes


class FirestoreErasureStore:
    """Use with already-authorized transport, never mount a request-facing route."""

    def __init__(self, db, *, demo=False, clock=time.time, _binding=None):
        project = _DEMO_PROJECT if demo is True else PREVIEW
        host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
        endpoint = (
            f"http://{host}/v1/projects/{project}/databases/(default)/documents"
            if demo is True else f"https://firestore.googleapis.com/v1/projects/{project}/databases/(default)/documents"
        )
        if (getattr(db, "url", None) != endpoint
                or (demo is True and not re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host))
                or (demo is not True and (host or os.getenv("FIREBASE_AUTH_EMULATOR_HOST")))):
            _fail()
        self._db, self._clock, self._binding, self._demo = db, clock, _binding, demo

    def _now(self):
        value = int(self._clock())
        if value <= 0:
            _fail()
        return value

    def start_verified(self, verified, *, confirm):
        """Use auth output directly; do not construct it from a WSGI body."""
        if type(verified) is not VerifiedErasureAuthentication:
            _fail()
        bound = FirestoreErasureStore(self._db, demo=self._demo, clock=self._clock, _binding=verified)
        return start(bound, verified.identity, confirm=confirm, now=self._now())

    def accept_verified(self, verified, *, confirm):
        """Durably accept the authenticated user's consent before checking readiness."""
        if type(verified) is not VerifiedErasureAuthentication:
            _fail()
        store = self
        opaque = secrets.token_hex(32)
        receipt = None

        class Intake:
            def begin(self, key, uid):
                nonlocal receipt
                generation = verified.created_at_ms
                if (type(generation) is not int or not 0 < generation // 1000 <= verified.identity.auth_at
                        or _job_key(uid) != key):
                    _fail()
                db = store._db
                path = (_JOB, key)

                def plan(tx):
                    row, = db.read(tx, path)
                    current = _data(row)
                    if row:
                        if (current.get("state") not in ("requested", "active")
                                or current.get("uid") != uid or current.get("createdAtMs") != generation):
                            _fail()
                        old_handle = current.get("clientReceipt")
                        if type(old_handle) is str and _HEX.fullmatch(old_handle):
                            status, = db.read(tx, (_USER_RECEIPT, old_handle))
                            if _data(status) != {"state": "in_process"}:
                                _fail()
                            return old_handle, []
                        return opaque, [
                            _doc_write(db, path, current | {"clientReceipt": opaque}, row),
                            _doc_write(db, (_USER_RECEIPT, opaque), {"state": "in_process"}),
                        ]
                    accepted_at = store._now()
                    if not 0 <= accepted_at - verified.identity.auth_at <= FRESH_SECONDS:
                        _fail()
                    fields = {"state": "requested", "uid": uid, "createdAtMs": generation,
                              "acceptedAt": accepted_at, "clientReceipt": opaque} | _progress_data(Progress())
                    return opaque, [
                        _doc_write(db, path, fields),
                        _doc_write(db, (_USER_RECEIPT, opaque), {"state": "in_process"}),
                    ]

                receipt = db.transact(plan)

        key = start(Intake(), verified.identity, confirm=confirm, now=self._now())
        if type(receipt) is not str or not _HEX.fullmatch(receipt):
            _fail()
        return AcceptedErasure(key, receipt)

    def promote_requested(self, key, current_generation):
        """Install existing fences after durable intake; called by a trusted worker.

        current_generation(uid) must read the authoritative current Firebase Auth
        generation. No user-supplied generations or ordinary device claims qualify.
        """
        if type(key) is not str or _HEX.fullmatch(key) is None or not callable(current_generation):
            _fail()
        db = self._db
        path = (_JOB, key)

        def plan(tx):
            row, = db.read(tx, path)
            current = _data(row)
            if current.get("state") != "requested" or current.get("nextPromotionAt", 0) > self._now():
                return False, []
            uid = current.get("uid")
            generation = current.get("createdAtMs")
            if (_job_key(uid) != key or type(generation) is not int or generation <= 0
                    or current_generation(uid) != generation):
                _fail()
            gates = _paths(uid)
            vector, expert = db.read(tx, *gates)
            before = tuple(_data(g).get("state", "visible") for g in (vector, expert))
            if before[0] != before[1] or before[0] not in ("visible", "hidden"):
                _fail()
            writes = _vector_fence(db, tx, uid)
            if current_generation(uid) != generation:
                _fail()
            fields = current | {"state": "active", "startedAt": self._now()}
            writes.append(_doc_write(db, path, fields, row))
            for gate, previous in zip(gates, (vector, expert), strict=True):
                writes.append(_doc_write(db, gate, {"state": "erasing", "operation": key}, previous))
            return True, writes

        return db.transact(plan)

    def defer_requested(self, key):
        """Bound readiness retries without requiring repeat consent."""
        if type(key) is not str or _HEX.fullmatch(key) is None:
            _fail()
        db = self._db
        path = (_JOB, key)

        def plan(tx):
            row, = db.read(tx, path)
            data = _data(row)
            now = self._now()
            previous, next_at = data.get("promotionBackoffStep", 0), data.get("nextPromotionAt", 0)
            if data.get("state") != "requested" or next_at > now:
                return False, []
            if type(previous) is not int or not 0 <= previous <= 9:
                _fail()
            step = min(previous + 1, 9)
            fields = data | {"promotionBackoffStep": step, "nextPromotionAt": now + min(300, 2 ** step)}
            return True, [_doc_write(db, path, fields, row)]

        return db.transact(plan)

    def begin(self, key, uid):
        binding = self._binding
        if (type(binding) is not VerifiedErasureAuthentication or binding.identity.uid != uid
                or _job_key(uid) != key or type(binding.created_at_ms) is not int
                or not 0 < binding.created_at_ms // 1000 <= binding.identity.auth_at):
            _fail()
        db = self._db
        path = (_JOB, key)
        gates = _paths(uid)

        def plan(tx):
            row, vector, expert = db.read(tx, path, *gates)
            current = _data(row)
            if row:
                if (current.get("state") != "active" or current.get("uid") != uid
                        or current.get("createdAtMs") != binding.created_at_ms
                        or not _active_fence(vector, expert, key)):
                    _fail()
                return None, []
            before = tuple(_data(g).get("state", "visible") for g in (vector, expert))
            if before[0] != before[1] or before[0] not in ("visible", "hidden"):
                _fail()
            writes = _vector_fence(db, tx, uid)
            started_at = self._now()
            if not 0 <= started_at - binding.identity.auth_at <= FRESH_SECONDS:
                _fail()
            fields = {"state": "active", "uid": uid, "createdAtMs": binding.created_at_ms,
                      "startedAt": started_at} | _progress_data(Progress())
            writes.append(_doc_write(db, path, fields, row))
            for gate, previous in zip(gates, (vector, expert), strict=True):
                writes.append(_doc_write(db, gate, {"state": "erasing", "operation": key}, previous))
            return None, writes

        return db.transact(plan)

    def claim(self, key, now, lease_seconds):
        return self._claim(key, now, lease_seconds, data_only=False)

    def claim_data(self, key, now, lease_seconds):
        """Keep the Auth phase available only to the separate terminal claimant."""
        return self._claim(key, now, lease_seconds, data_only=True)

    def _claim(self, key, now, lease_seconds, *, data_only):
        if type(key) is not str or not _HEX.fullmatch(key) or type(lease_seconds) is not int or lease_seconds != LEASE_SECONDS:
            _fail()
        if type(now) is not int or not 0 <= self._now() - now <= 3:
            _fail()
        db = self._db
        path = (_JOB, key)
        token = secrets.token_hex(32)
        digest = sha256(token.encode("ascii")).hexdigest()

        def plan(tx):
            row, = db.read(tx, path)
            data = _data(row)
            if data.get("state") != "active":
                return None, []
            current = self._now()
            uid, progress = _checked_owner(data, key), _progress(data)
            if data_only and progress.phase is Phase.AUTH:
                return None, []
            if progress.blocked or progress.not_before > current or data.get("leaseUntil", 0) > current:
                return None, []
            if not _active_fence(*db.read(tx, *_paths(uid)), key):
                _fail()
            next_state = data | {"leaseDigest": digest, "leaseUntil": current + LEASE_SECONDS, "workAt": now}
            return Lease(key, token, uid, progress), [_doc_write(db, path, next_state, row)]

        return db.transact(plan)

    def _held(self, tx, lease):
        db = self._db
        if (type(lease) is not Lease or _job_key(lease.owner_uid) != lease.key
                or type(lease.token) is not str or not _HEX.fullmatch(lease.token)):
            _fail()
        path = (_JOB, lease.key)
        gates = _paths(lease.owner_uid)
        row, vector, expert = db.read(tx, path, *gates)
        data = _data(row)
        if (data.get("state") != "active" or data.get("leaseDigest") != sha256(lease.token.encode("ascii")).hexdigest()
                or data.get("leaseUntil", 0) <= self._now()):
            return None
        if (_checked_owner(data, lease.key) != lease.owner_uid or _progress(data) != lease.progress
                or not _active_fence(vector, expert, lease.key)):
            _fail()
        return path, row, gates, (vector, expert)

    def assert_current_in_transaction(self, tx, lease):
        """For future worker mutations: call inside the SAME Firestore transaction.

        Return the privately pinned generation to compare to current Auth before
        destructive work. This does not implement conditional external Auth deletion.
        """
        held = self._held(tx, lease)
        if held is None:
            _fail()
        return held[1].fields["createdAtMs"]

    def save(self, lease, progress):
        db = self._db

        def plan(tx):
            held = self._held(tx, lease)
            if held is None:
                return False, []
            path, row, _, _ = held
            data = _data(row)
            _transition(lease.progress, progress, data["workAt"])
            next_state = {k: v for k, v in data.items() if k not in ("leaseDigest", "leaseUntil", "workAt")}
            return True, [_doc_write(db, path, next_state | _progress_data(progress), row)]

        return db.transact(plan)

    def retry_after_residue(self, lease, phase):
        if lease.progress.phase is not Phase.VERIFY or phase not in PHASES[1:PHASES.index(Phase.VERIFY)]:
            _fail()
        db = self._db

        def plan(tx):
            held = self._held(tx, lease)
            if held is None:
                return False, []
            path, row, _, _ = held
            data = _data(row)
            previous = data.get("residueBackoffStep", 0)
            if type(previous) is not int or not 0 <= previous <= 9:
                _fail()
            step = min(previous + 1, 9)
            progress = Progress(phase=phase, not_before=self._now() + min(300, 2 ** step))
            fields = {k: v for k, v in data.items() if k not in ("leaseDigest", "leaseUntil", "workAt")}
            fields |= _progress_data(progress) | {"residueBackoffStep": step}
            return True, [_doc_write(db, path, fields, row)]

        return db.transact(plan)

    def complete(self, lease):
        db = self._db

        def plan(tx):
            held = self._held(tx, lease)
            if held is None:
                return False, []
            if lease.progress.phase != Phase.AUTH:
                _fail()
            path, row, gates, markers = held
            until = self._now() + _RECEIPT_SECONDS
            writes = [_doc_write(db, path, {"state": "complete", "expiresAt": until}, row)]
            handle = _data(row).get("clientReceipt")
            if handle is not None:
                if type(handle) is not str or not _HEX.fullmatch(handle):
                    _fail()
                receipt_path = (_USER_RECEIPT, handle)
                receipt, = db.read(tx, receipt_path)
                if _data(receipt) != {"state": "in_process"}:
                    _fail()
                writes.append(_doc_write(db, receipt_path, {"state": "complete", "expiresAt": until}, receipt))
            for gate, marker in zip(gates, markers, strict=True):
                writes.append(_doc_write(
                    db, gate, {"state": "erasing", "operation": lease.key, "expiresAt": until}, marker,
                ))
            return True, writes

        return db.transact(plan)

    def purge_expired_receipt(self, uid):
        """For a bounded trusted scan of expired exact-UID marker IDs only."""
        db = self._db
        key = _job_key(uid)
        path = (_JOB, key)
        gates = _paths(uid)

        def plan(tx):
            row, vector, expert = db.read(tx, path, *gates)
            data = _data(row)
            until = data.get("expiresAt")
            if data.get("state") != "complete" or type(until) is not int or self._now() < until:
                return False, []
            expected = {"state": "erasing", "operation": key, "expiresAt": until}
            if any(_data(marker) != expected for marker in (vector, expert)):
                _fail()
            return True, [_delete(db, p, d) for p, d in zip((path, *gates), (row, vector, expert), strict=True)]

        return db.transact(plan)


def _active_fence(vector, expert, key):
    expected = {"state": "erasing", "operation": key}
    return _data(vector) == expected and _data(expert) == expected


def _checked_owner(data, key):
    uid, creation = data.get("uid"), data.get("createdAtMs")
    if _job_key(uid) != key or type(creation) is not int or creation <= 0:
        _fail()
    return uid
