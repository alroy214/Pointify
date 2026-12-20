"""Shared native proof store, strictly disposable Firestore emulator only."""
from hashlib import sha256
import os
import re
from secrets import token_urlsafe

from firestore_server import Firestore
from vector_account_visibility import _visibility_change_plan, VisibilityUnavailable
from visibility_app_proof_demo import Binding, TTL, VisibilityAppProofDemo, _require

PROJECT = "demo-pointify-durable-proof"
COLLECTION = "syntheticVisibilityAppProofs"
_TOKEN = re.compile(r"[A-Za-z0-9_-]{43}")
_VALID_FIELDS = {"owner", "session", "action", "revision", "expiresAt"}


class DurableVisibilityProofDemo(VisibilityAppProofDemo):
    """No routes/provider wiring. Use the same database for proof and mutation."""

    def __init__(self, db, **kwargs):
        super().__init__(**kwargs)
        self._db = db
        self._loopback()

    def _loopback(self):
        host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
        _require(type(self._db) is Firestore and re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host)
                 and self._db.url == f"http://{host}/v1/projects/{PROJECT}/databases/(default)/documents")

    def _path(self, kind, token):
        _require(kind in ("nonce", "ticket") and type(token) is str and _TOKEN.fullmatch(token))
        return COLLECTION, sha256(f"{kind}:{token}".encode("ascii")).hexdigest()

    def _owner_key(self, uid):
        return uid

    def _admit(self, tx, kind, ident, now):
        return []

    def _put(self, kind, ident, now, expires=None):
        self._loopback()
        token = token_urlsafe(32)
        path = self._path(kind, token)
        expires_at = min(now + TTL, ident.expires_at, expires if expires is not None else now + TTL)
        _require(now < expires_at)
        record = {"owner": self._owner_key(ident.owner), "session": ident.session, "action": ident.action,
                  "revision": ident.revision if ident.revision is not None else "", "expiresAt": expires_at}
        def body(tx):
            writes = self._admit(tx, kind, ident, now)
            return token, [*writes, self._db.write(path, record, exists=False)]
        return self._db.transact(body)

    def _take_plan(self, tx, kind, token, ident):
        path = self._path(kind, token)
        row, = self._db.read(tx, path)
        _require(row is not None and row.fields.keys() == _VALID_FIELDS)
        data = row.fields
        candidate = Binding(data["owner"], data["session"], data["action"], data["revision"] or None,
                            data["expiresAt"])
        now = self._clock()
        _require(type(now) is int and type(candidate.expires_at) is int
                 and now < min(candidate.expires_at, ident.expires_at)
                 and type(candidate.session) is str and self._same(
                     Binding(self._owner_key(ident.owner), ident.session, ident.action, ident.revision,
                             ident.expires_at), candidate))
        return candidate.expires_at, {"delete": self._db.path(path), "currentDocument": {"updateTime": row.version}}

    def _before_standalone_take(self, tx, ident):
        pass

    def _take(self, kind, token, ident, now):
        self._loopback()

        def body(tx):
            self._before_standalone_take(tx, ident)
            expiry, delete = self._take_plan(tx, kind, token, ident)
            return expiry, [delete]

        return self._db.transact(body)

    def consume(self, *, bearer, action, revision, ticket):
        # Read-only operations can consume independently. Mutations cannot call
        # this and then write visibility separately.
        _require(action == "review")
        return super().consume(bearer=bearer, action=action, revision=revision, ticket=ticket)

    def _prepare_account_catalog_invalidation(self, tx, ident, action):
        return []

    def consume_and_change(self, *, bearer, hidden, revision, ticket, require_ready):
        self._loopback()
        _require(type(hidden) is bool)
        action = "hide" if hidden else "restore"
        _, ident = self._identity(bearer, action, revision)
        visibility = _visibility_change_plan(self._db, verified_uid=ident.owner, email_verified=True,
                                            hidden=hidden, expected_revision=int(revision),
                                            require_ready=require_ready)

        def body(tx):
            expires_at, delete = self._take_plan(tx, "ticket", ticket, ident)
            # A conflict/readiness failure raises and leaves the ticket unused;
            # already-successful requests always consume even if state no-ops.
            result, writes = visibility(tx)
            catalog = self._prepare_account_catalog_invalidation(tx, ident, action) if writes else []
            if self._clock() >= min(expires_at, ident.expires_at):
                raise VisibilityUnavailable("demo proof expired during transaction")
            return result, [delete, *writes, *catalog]

        return self._db.transact(body)
