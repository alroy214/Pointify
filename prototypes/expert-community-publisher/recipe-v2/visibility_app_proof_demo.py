"""Unwired, in-process demo for Pointify Preview Android visibility app proofs."""
from dataclasses import dataclass
from hashlib import sha256
from hmac import compare_digest
import re
from secrets import token_urlsafe
from threading import Lock

PROJECT = "pointify-community-preview"
ISSUER = "https://securetoken.google.com/" + PROJECT
PACKAGE = "com.alroy.pointify.preview"
TTL = 45
MAX_ENTRIES = 64
_MAX_REVISION = (1 << 63) - 1
_CRED = re.compile(r"[A-Za-z0-9._-]{1,8192}")
_UID = re.compile(r"synthetic_[A-Za-z0-9_-]{1,100}")
_HEX = re.compile(r"[a-f0-9]{64}")
_REV = re.compile(r"0|[1-9][0-9]{0,18}")


class ProofUnavailable(PermissionError):
    pass


@dataclass(frozen=True, slots=True)
class VerifiedAppAttestation:
    """Returned by a trusted provider verifying signature, nonce and freshness.

    Provider verification must also reject unregistered/untrusted app instances.
    No claim object is deserialized from the request in this module.
    """
    project: str
    package: str
    cert_sha256: str
    nonce: str
    expires_at: int


@dataclass(frozen=True, slots=True)
class Binding:
    owner: str
    session: str
    action: str
    revision: str | None
    expires_at: int


def _require(ok):
    if not ok:
        raise ProofUnavailable("visibility app proof unavailable")


def _text(value, pattern):
    return type(value) is str and pattern.fullmatch(value) is not None


class VisibilityAppProofDemo:
    """Fixture-only process-local lifecycle; no provider credentials or mounted endpoint."""

    def __init__(self, *, verify_firebase_revoked_checked, verify_registered_app,
                 registered_cert_sha256, clock):
        _require(all(callable(x) for x in (verify_firebase_revoked_checked, verify_registered_app, clock))
                 and _text(registered_cert_sha256, _HEX))
        self._firebase = verify_firebase_revoked_checked
        self._app = verify_registered_app
        self._cert = registered_cert_sha256
        self._clock = clock
        self._lock = Lock()
        self._entries = {}

    def _valid_owner(self, uid):
        return _text(uid, _UID)

    def _identity(self, bearer, action, revision):
        _require(_text(bearer, _CRED))
        _require((action == "review" and revision is None)
                 or (action in ("hide", "restore")
                     and _text(revision, _REV)
                     and int(revision) <= _MAX_REVISION))
        try:
            now = self._clock()
            claims = self._firebase(bearer)
            _require(type(now) is int and type(claims) is dict)
            uid, exp, iat = claims.get("sub"), claims.get("exp"), claims.get("iat")
            _require(self._valid_owner(uid) and claims.get("uid") == uid and claims.get("email_verified") is True
                     and claims.get("aud") == PROJECT and claims.get("iss") == ISSUER
                     and type(iat) is int and type(exp) is int and iat <= now < exp)
        except Exception:
            raise ProofUnavailable("visibility app proof unavailable") from None
        return now, Binding(uid, sha256(bearer.encode("ascii")).hexdigest(), action, revision, exp)

    def _same(self, observed, expected):
        return (observed.owner == expected.owner and compare_digest(observed.session, expected.session)
                and observed.action == expected.action and observed.revision == expected.revision)

    def _put(self, kind, ident, now, expires=None):
        with self._lock:
            self._entries = {key: row for key, row in self._entries.items() if now < row.expires_at}
            _require(len(self._entries) < MAX_ENTRIES)
            token = token_urlsafe(32)
            key = (kind, sha256(token.encode("ascii")).digest())
            _require(key not in self._entries)
            expires_at = min(now + TTL, ident.expires_at, expires if expires is not None else now + TTL)
            _require(now < expires_at)
            self._entries[key] = Binding(ident.owner, ident.session, ident.action, ident.revision, expires_at)
            return token

    def _take(self, kind, token, ident, now):
        _require(_text(token, _CRED))
        with self._lock:
            key = (kind, sha256(token.encode("ascii")).digest())
            record = self._entries.get(key)
            _require(record is not None and now < record.expires_at and self._same(ident, record))
            del self._entries[key]
            return record.expires_at

    def challenge(self, *, bearer, action, revision):
        now, ident = self._identity(bearer, action, revision)
        return self._put("nonce", ident, now)

    def issue(self, *, bearer, action, revision, nonce, attestation):
        now, ident = self._identity(bearer, action, revision)
        _require(_text(attestation, _CRED))
        # Consume the bound nonce before verification: one provider attempt per challenge.
        expiry = self._take("nonce", nonce, ident, now)
        try:
            evidence = self._app(attestation, expected_nonce=nonce)
            latest, again = self._identity(bearer, action, revision)
            _require(type(evidence) is VerifiedAppAttestation and evidence.project == PROJECT
                     and evidence.package == PACKAGE and _text(evidence.cert_sha256, _HEX)
                     and compare_digest(evidence.cert_sha256, self._cert)
                     and _text(evidence.nonce, _CRED) and compare_digest(evidence.nonce, nonce)
                     and type(evidence.expires_at) is int and now <= latest < min(expiry, evidence.expires_at)
                     and self._same(ident, again))
        except Exception:
            raise ProofUnavailable("visibility app proof unavailable") from None
        return self._put("ticket", again, latest, min(expiry, evidence.expires_at))

    def consume(self, *, bearer, action, revision, ticket):
        now, ident = self._identity(bearer, action, revision)
        self._take("ticket", ticket, ident, now)
        return ident.owner
