"""Convert revocation-checked Firebase Preview claims to the erasure identity.

This is not a route or a credential provider. The existing Expert verifier is
deliberately not reused, because it does not check Auth revocation or retain
auth_time. Only a separately configured trusted Preview Admin app is accepted.
"""
from dataclasses import dataclass
import os
import re
import time

from account_erasure import FRESH_SECONDS, PREVIEW, Rejected, VerifiedIdentity

_ISSUER = f"https://securetoken.google.com/{PREVIEW}"
_TOKEN = re.compile(r"[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+")
_UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_PROVIDER = {"password", "google.com"}
_DENIAL = "fresh verified Preview authentication required"


@dataclass(frozen=True, slots=True)
class VerifiedErasureAuthentication:
    """Identity and account generation, never serialized to a client."""

    identity: VerifiedIdentity
    created_at_ms: int


def _timestamp(claims, name):
    value = claims.get(name)
    if type(value) is not int or value <= 0:
        raise Rejected(_DENIAL)
    return value


def _identity_from_verified_claims(claims, now):
    if type(claims) is not dict or type(now) is not int or now <= 0:
        raise Rejected(_DENIAL)
    sub = claims.get("sub")
    firebase = claims.get("firebase")
    if (
        claims.get("aud") != PREVIEW or claims.get("iss") != _ISSUER
        or type(sub) is not str or _UID.fullmatch(sub) is None or claims.get("uid") != sub
        or claims.get("email_verified") is not True
        or type(firebase) is not dict or "tenant" in firebase
        or type(firebase.get("sign_in_provider")) is not str
        or firebase["sign_in_provider"] not in _PROVIDER
    ):
        raise Rejected(_DENIAL)
    auth_at = _timestamp(claims, "auth_time")
    issued_at = _timestamp(claims, "iat")
    expires_at = _timestamp(claims, "exp")
    if not (auth_at <= issued_at <= now < expires_at and now - auth_at <= FRESH_SECONDS):
        raise Rejected(_DENIAL)
    return VerifiedIdentity(uid=sub, project=PREVIEW, email_verified=True, auth_at=auth_at)


def _confirmed_account(identity, user, now):
    cutoff = getattr(user, "tokens_valid_after_timestamp", None)
    created = getattr(getattr(user, "user_metadata", None), "creation_timestamp", None)
    if (
        getattr(user, "uid", None) != identity.uid
        or getattr(user, "email_verified", None) is not True
        or getattr(user, "disabled", None) is not False
        or type(cutoff) is not int or cutoff < 0 or identity.auth_at * 1000 < cutoff
        or type(created) is not int or created <= 0
        or not created // 1000 <= identity.auth_at <= now
    ):
        raise Rejected(_DENIAL)
    return VerifiedErasureAuthentication(identity=identity, created_at_ms=created)


def preview_erasure_verifier(admin_app, *, clock=time.time):
    """Bind the Admin SDK to a dedicated, already configured Preview app.

    The returned callable accepts a single bearer token, not header/body
    claims or an externally supplied time. Use server-side only. The trusted
    route must separately require an explicit deletion confirmation and
    maintain the erasure state machine's final start check.
    """
    if getattr(admin_app, "project_id", None) != PREVIEW or os.getenv("FIREBASE_AUTH_EMULATOR_HOST"):
        raise Rejected(_DENIAL)
    try:
        from firebase_admin import auth
    except ImportError:
        raise Rejected(_DENIAL) from None

    def verify(token):
        if (
            os.getenv("FIREBASE_AUTH_EMULATOR_HOST")
            or type(token) is not str or not 1 <= len(token) <= 8192 or _TOKEN.fullmatch(token) is None
        ):
            raise Rejected(_DENIAL)
        try:
            claims = auth.verify_id_token(token, app=admin_app, check_revoked=True, clock_skew_seconds=0)
            now = int(clock())
        except Exception:
            # Never emit bearer text, Auth provider responses or account details.
            raise Rejected(_DENIAL) from None
        identity = _identity_from_verified_claims(claims, now)
        # The Python Admin SDK currently checks revocation against iat. Require
        # the actual authentication time to be on or after the user's cutoff too.
        try:
            user = auth.get_user(identity.uid, app=admin_app)
            account_now = int(clock())
        except Exception:
            raise Rejected(_DENIAL) from None
        if not 0 <= account_now - identity.auth_at <= FRESH_SECONDS or account_now >= claims["exp"]:
            raise Rejected(_DENIAL)
        return _confirmed_account(identity, user, account_now)

    return verify
