"""Unmounted handler for native Preview-only reversible account visibility."""
from hashlib import sha256
import os
import re

from account_visibility_transport import PROJECT, ROUTE, _body, _reply
from durable_visibility_proof_demo import DurableVisibilityProofDemo, PROJECT as DEMO_PROJECT
from firestore_server import Firestore
from vector_account_visibility import VisibilityUnavailable, read_visibility
from visibility_app_proof_demo import _require, _text

_PREVIEW_PREFIX = f"https://firestore.googleapis.com/v1/projects/{PROJECT}/databases/(default)/documents"
_UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_BEARER = re.compile(r"Bearer ([A-Za-z0-9._-]{1,8192})")
_QUOTA = "nativePreviewVisibilityProofLimits"
LIVE_RECEIPTS = "nativePreviewVisibilityProofReceipts"
_TICKET = re.compile(r"[A-Za-z0-9_-]{43}")


def _right_transport(db, demo):
    if type(db) is not Firestore:
        return False
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    if demo is True:
        return bool(re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host)
                    and db.url == f"http://{host}/v1/projects/{DEMO_PROJECT}/databases/(default)/documents")
    return (demo is False and not host and not os.getenv("FIREBASE_AUTH_EMULATOR_HOST")
            and db.url == _PREVIEW_PREFIX)


class _TrustedPreviewProofs(DurableVisibilityProofDemo):
    """Same atomic backend as #186, bound to explicitly configured Preview evidence."""

    def __init__(self, db, *, demo, admission, require_ready, materialized_catalog=False, **providers):
        self._demo = demo
        self._admission = admission
        self._require_ready = require_ready
        self._materialized_catalog = materialized_catalog is True and demo is False
        super().__init__(db, **providers)

    def _loopback(self):
        _require(_right_transport(self._db, self._demo))

    def _valid_owner(self, uid):
        # Demo can never process a live principal.
        return super()._valid_owner(uid) if self._demo else _text(uid, _UID)

    def _path(self, kind, token):
        fixture_path = super()._path(kind, token)
        return fixture_path if self._demo else (LIVE_RECEIPTS, fixture_path[1])

    def _owner_key(self, uid):
        return sha256(uid.encode("ascii")).hexdigest()

    def _prepare_account_catalog_invalidation(self, tx, ident, action):
        if not self._materialized_catalog:
            return []
        from materialized_gallery_catalog import prepare_account_visibility_catalog_dirty

        try:
            return [prepare_account_visibility_catalog_dirty(self._db, tx, self._owner_key(ident.owner), action)]
        except Exception:
            raise RuntimeError("catalog invalidation unavailable") from None

    def _before_standalone_take(self, tx, ident):
        if self._require_ready(self._db, tx, ident.owner) is not True:
            raise VisibilityUnavailable("visibility attribution unavailable")

    def _admit(self, tx, kind, ident, now):
        # A challenge/ticket must not allocate a receipt or use quota while
        # the owning account's attribution fence is unavailable.
        self._before_standalone_take(tx, ident)
        # A mounted service supplies a bounded abuse/record-lifecycle policy
        # in the same transaction; this must return its trusted quota writes.
        owner_key = self._owner_key(ident.owner)
        allowed = {self._db.path((_QUOTA, name)) for name in (owner_key, "global")}
        plan = self._admission(self._db, tx, kind, owner_key, now)
        _require(type(plan) is list and len(plan) <= 2)
        touched = set()
        for write in plan:
            _require(type(write) is dict and set(write) <= {"update", "updateMask", "currentDocument"}
                     and type(write.get("update")) is dict)
            name = write["update"].get("name")
            _require(type(name) is str and name in allowed and name not in touched)
            touched.add(name)
        return plan


class PreviewNativeVisibilityFunction:
    """Explicit server dependencies only; never mount by importing this file."""

    def __init__(self, db=None, *, enabled=False, demo=False, verify_firebase_revoked_checked=None,
                 verify_registered_app=None, registered_cert_sha256=None, clock=None,
                 admit_proof=None, prove_attribution=None, prove_receipt_storage_ready=None, materialized_catalog=False):
        self._db, self._demo = db, demo
        self._proofs = None
        self._prove_attribution = prove_attribution
        self._prove_storage = prove_receipt_storage_ready
        if (enabled is not True or not _right_transport(db, demo)
                or not all(callable(dep) for dep in (verify_firebase_revoked_checked, verify_registered_app, clock,
                                                     admit_proof, prove_attribution, prove_receipt_storage_ready))):
            return
        try:
            self._proofs = _TrustedPreviewProofs(
                db, demo=demo, admission=admit_proof, require_ready=self._ready, clock=clock,
                materialized_catalog=materialized_catalog,
                verify_firebase_revoked_checked=verify_firebase_revoked_checked,
                verify_registered_app=verify_registered_app, registered_cert_sha256=registered_cert_sha256,
            )
        except PermissionError:
            pass

    def _require_available(self):
        if (self._proofs is None or not _right_transport(self._db, self._demo)
                or self._prove_storage(self._db) is not True):
            raise VisibilityUnavailable("visibility storage and writer policy not ready")
        return self._proofs

    def challenge(self, *, bearer, action, revision):
        """Internal issuer entry point for an explicitly approved native transport."""
        return self._require_available().challenge(bearer=bearer, action=action, revision=revision)

    def issue(self, *, bearer, action, revision, challenge, evidence):
        return self._require_available().issue(bearer=bearer, action=action, revision=revision,
                                               nonce=challenge, attestation=evidence)

    def _ready(self, db, tx, uid):
        try:
            policy, = db.read(tx, ("config", "expertRecipeQueue"), mask=["requireAttributedPublicMedia"])
        except KeyError as error:
            # An existing document with no projected fields can omit 'fields'.
            if error.args != ("fields",):
                raise
            return False
        return bool(policy and policy.fields.get("requireAttributedPublicMedia") is True
                    and self._prove_attribution(db, tx, uid) is True)

    def __call__(self, env, start):
        if env.get("PATH_INFO") != ROUTE:
            return _reply(start, "404 Not Found", {"error":"not_found"})
        method = env.get("REQUEST_METHOD")
        if method not in ("GET", "POST"):
            return _reply(start, "405 Method Not Allowed", {"error":"invalid_method"})
        try:
            proofs = self._require_available()
        except Exception:
            return _reply(start, "503 Service Unavailable", {"error":"visibility_unavailable"})
        try:
            if env.get("QUERY_STRING", "") or env.get("HTTP_TRANSFER_ENCODING") or env.get("HTTP_CONTENT_ENCODING"):
                raise ValueError
            header, ticket = env.get("HTTP_AUTHORIZATION"), env.get("HTTP_X_POINTIFY_APP_PROOF")
            auth = _BEARER.fullmatch(header) if type(header) is str else None
            if auth is None or not _text(ticket, _TICKET):
                raise PermissionError
            bearer = auth.group(1)
            if method == "GET":
                if env.get("CONTENT_LENGTH", "0") not in ("", "0"):
                    raise ValueError
                uid = proofs.consume(bearer=bearer, action="review", revision=None, ticket=ticket)
                result = read_visibility(self._db, verified_uid=uid, email_verified=True, require_ready=self._ready)
            else:
                hidden, revision = _body(env)
                result = proofs.consume_and_change(bearer=bearer, hidden=hidden, revision=str(revision),
                                                   ticket=ticket, require_ready=self._ready)
            return _reply(start, "200 OK", {"hidden":result["state"] == "hidden", "revision":str(result["revision"])})
        except PermissionError:
            return _reply(start, "403 Forbidden", {"error":"verification_required"})
        except (ValueError, KeyError, TypeError, UnicodeError):
            return _reply(start, "400 Bad Request", {"error":"invalid_request"})
        except VisibilityUnavailable:
            return _reply(start, "409 Conflict", {"error":"visibility_unavailable"})
        except Exception:
            return _reply(start, "503 Service Unavailable", {"error":"visibility_unavailable"})
