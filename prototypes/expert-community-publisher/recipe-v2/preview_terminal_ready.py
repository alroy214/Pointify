"""Private Preview AUTH handoff. Disabled by default; no account or credential action."""
from dataclasses import dataclass, field
from hashlib import sha256
from hmac import compare_digest
import os
import re
import secrets
import time

from account_erasure import Lease, PREVIEW, Phase, Rejected
from erasure_store import FirestoreErasureStore, _job_key
from firestore_server import Document, STAMP, decode_fields

_ROOT = "communityAccountErasureTerminalHandoffs"
_URL = f"https://firestore.googleapis.com/v1/projects/{PREVIEW}/databases/(default)/documents"
_HEX = re.compile(r"[a-f0-9]{64}")
_TTL = 30
_PROOF_AGE = 15
COMPLETE_OWNER_SCOPE = frozenset((
    "profile_handle_and_social", "vector_roots_and_descendants",
    "curated_entitlements_and_board", "current_and_legacy_expert_public_private",
    "expert_recipes_quotas_and_lineage", "private_cloud_backup", "known_external_public_reads",
))


@dataclass(frozen=True, slots=True)
class VerifiedCompleteAbsence:
    operation: str
    generation: int
    checked_at: int
    scopes: frozenset[str]
    no_associated_records: bool


@dataclass(frozen=True, slots=True)
class VerifiedUidLifecycleWindow:
    """External authoritative proof, not a config value or Firebase generation lookup."""
    operation: str
    generation: int
    revision: str
    checked_at: int
    protected_until: int
    mechanically_exclusive: bool
    irreversible_attempt_fenced_until_reconciliation: bool
    original_auth_present: bool


@dataclass(frozen=True, slots=True)
class TerminalReady:
    operation: str
    generation: int
    expires_at: int
    nonce: str = field(repr=False)


@dataclass(frozen=True, slots=True)
class ReservedTerminalAttempt:
    """One reserved attempt; never evidence of dispatch or completed erasure."""
    operation: str
    generation: int
    authority_revision: str
    reserved_at: int
    expires_at: int


def _closed():
    raise Rejected("terminal handoff unavailable")


def _hex(value):
    return type(value) is str and bool(_HEX.fullmatch(value))


def _digest(nonce):
    return sha256(b"pointify-preview-terminal-ready-v1:" + nonce.encode("ascii")).hexdigest()


def _preview():
    return (os.getenv("GOOGLE_CLOUD_PROJECT") == PREVIEW
            and not os.getenv("FIRESTORE_EMULATOR_HOST") and not os.getenv("FIREBASE_AUTH_EMULATOR_HOST"))


def _read_exact(db, tx, path):
    name = db.path(path)
    rows = db.request("POST", ":batchGet", {"documents": [name], "transaction": tx})
    if type(rows) is not list or len(rows) != 1 or type(rows[0]) is not dict:
        _closed()
    row = rows[0]
    if "found" not in row and row.get("missing") == name:
        return None
    doc = row.get("found")
    if (type(doc) is not dict or doc.get("name") != name or "missing" in row
            or type(doc.get("updateTime")) is not str or not STAMP.fullmatch(doc["updateTime"])
            or type(doc.get("fields")) is not dict):
        _closed()
    return Document(doc["updateTime"], decode_fields(doc["fields"]))


class PreviewTerminalReadyHandoff:
    """Worker-only durable prepare/consume. No implicit Auth, HTTP, or status wiring."""

    def __init__(self, store, *, inspect_absence=None, inspect_lifecycle=None, clock=time.time, enabled=False):
        if (enabled is not True or not _preview() or type(store) is not FirestoreErasureStore
                or store._demo is not False or store._db.url != _URL
                or not all(callable(check) for check in (inspect_absence, inspect_lifecycle, clock))):
            _closed()
        self._store, self._db = store, store._db
        self._absence, self._lifecycle, self._clock = inspect_absence, inspect_lifecycle, clock

    def _bound(self, tx, lease):
        if (not _preview() or self._store._db is not self._db or self._db.url != _URL
                or type(lease) is not Lease or lease.progress.phase is not Phase.AUTH
                or lease.progress.cursor is not None or lease.progress.blocked is not False
                or _job_key(lease.owner_uid) != lease.key):
            _closed()
        generation = self._store.assert_current_in_transaction(tx, lease)
        if type(generation) is not int or not 0 < generation < 2**63:
            _closed()
        return generation

    def _observe(self, tx, lease, generation):
        absence = self._absence(self._db, tx, lease, generation)
        authority = self._lifecycle(self._db, tx, lease, generation)
        now = int(self._clock())
        if not 0 < now <= 2**63 - 1 - _TTL:
            _closed()
        if (type(absence) is not VerifiedCompleteAbsence or absence.operation != lease.key
                or type(absence.generation) is not int or absence.generation != generation
                or type(absence.checked_at) is not int or not 0 <= now - absence.checked_at <= _PROOF_AGE
                or type(absence.scopes) is not frozenset or absence.scopes != COMPLETE_OWNER_SCOPE
                or absence.no_associated_records is not True):
            _closed()
        if (type(authority) is not VerifiedUidLifecycleWindow or authority.operation != lease.key
                or type(authority.generation) is not int or authority.generation != generation
                or not _hex(authority.revision) or type(authority.checked_at) is not int
                or not 0 <= now - authority.checked_at <= _PROOF_AGE
                or type(authority.protected_until) is not int or not now < authority.protected_until < 2**63
                or authority.mechanically_exclusive is not True or authority.original_auth_present is not True
                or authority.irreversible_attempt_fenced_until_reconciliation is not True
                or self._bound(tx, lease) != generation):
            _closed()
        return now, authority

    def is_ready(self, lease, expected_generation):
        def check(tx):
            generation = self._bound(tx, lease)
            if generation != expected_generation or _read_exact(self._db, tx, (_ROOT, lease.key)) is not None:
                return False, []
            self._observe(tx, lease, generation)
            return True, []

        return self._db.transact(check, read_only=True)

    def prepare(self, lease):
        nonce = secrets.token_hex(32)

        def plan(tx):
            generation = self._bound(tx, lease)
            path = (_ROOT, lease.key)
            # Uncertain, expired, reserved and used state can't reissue this grant.
            if _read_exact(self._db, tx, path) is not None:
                _closed()
            now, authority = self._observe(tx, lease, generation)
            expires = min(now + _TTL, authority.protected_until)
            data = {"schema": 1, "state": "prepared", "generation": generation,
                    "revision": authority.revision, "issuedAt": now, "expiresAt": expires,
                    "digest": _digest(nonce)}
            return TerminalReady(lease.key, generation, expires, nonce), [self._db.write(path, data, exists=False)]

        return self._db.transact(plan)

    def consume_once(self, lease, ready):
        if type(ready) is not TerminalReady or not _hex(ready.nonce) or not _hex(ready.operation):
            _closed()

        def plan(tx):
            generation = self._bound(tx, lease)
            if (ready.operation != lease.key or type(ready.generation) is not int
                    or ready.generation != generation or type(ready.expires_at) is not int):
                _closed()
            path = (_ROOT, lease.key)
            stored = _read_exact(self._db, tx, path)
            data = {} if stored is None else stored.fields
            if (data.keys() != {"schema", "state", "generation", "revision", "issuedAt", "expiresAt", "digest"}
                    or type(data["schema"]) is not int or data["schema"] != 1 or data["state"] != "prepared"
                    or type(data["generation"]) is not int or data["generation"] != generation
                    or not _hex(data["revision"]) or not _hex(data["digest"])
                    or not compare_digest(data["digest"], _digest(ready.nonce))
                    or type(data["issuedAt"]) is not int or type(data["expiresAt"]) is not int
                    or data["expiresAt"] != ready.expires_at or not 0 < data["expiresAt"] - data["issuedAt"] <= _TTL):
                _closed()
            now, authority = self._observe(tx, lease, generation)
            if (not 0 < data["issuedAt"] <= now < data["expiresAt"] <= authority.protected_until
                    or authority.revision != data["revision"]):
                _closed()
            # Do not persist a usable nonce. If commit succeeded but response
            # was lost, there is no path to authorize a second attempt.
            spent = {"schema": 1, "state": "attempt_reserved", "generation": generation,
                     "revision": authority.revision, "reservedAt": now, "expiresAt": data["expiresAt"]}
            attempt = ReservedTerminalAttempt(lease.key, generation, authority.revision, now, ready.expires_at)
            return attempt, [self._db.write(path, spent, version=stored.version)]

        return self._db.transact(plan)
