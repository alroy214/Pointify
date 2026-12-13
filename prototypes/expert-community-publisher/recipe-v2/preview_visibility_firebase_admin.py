"""Dedicated Preview Firebase ID-token gate using the existing official Admin verifier."""
import os
import re
from time import time

from visibility_app_proof_demo import ISSUER, PROJECT

APP_NAME = "pointify-preview-native-visibility"
_BEARER = re.compile(r"[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+")
_UID = re.compile(r"[A-Za-z0-9_-]{1,128}")


def _live_context():
    return (os.getenv("GOOGLE_CLOUD_PROJECT") == PROJECT and not os.getenv("FIREBASE_AUTH_EMULATOR_HOST")
            and not os.getenv("FIRESTORE_EMULATOR_HOST"))


def preview_revoked_firebase_verifier(app=None, *, enabled=False):
    """Requires a separately initialized named Preview-only Admin app; never initializes credentials."""
    if enabled is not True or not _live_context() or app is None:
        return None
    try:
        import firebase_admin
        from http_gateway import firebase_verifier
        if (type(app) is not firebase_admin.App or firebase_admin.get_app(APP_NAME) is not app
                or app.name != APP_NAME or app.project_id != PROJECT
                or app.options.get("projectId") != PROJECT
                or type(app.options.get("httpTimeout")) is not int or not 1 <= app.options.get("httpTimeout") <= 8):
            return None
        verify = firebase_verifier(app)  # Official verify_id_token(... check_revoked=True); no weaker fallback.
    except Exception:
        return None

    def verify_token(bearer):
        if (not _live_context() or type(bearer) is not str or not 1 <= len(bearer) <= 8192
                or not _BEARER.fullmatch(bearer)):
            raise PermissionError("Firebase verification unavailable")
        try:
            claims = verify(bearer)
            if type(claims) is not dict:
                raise ValueError
            uid, sub = claims.get("uid"), claims.get("sub")
            issued, expiry, signed_in = (claims.get(key) for key in ("iat", "exp", "auth_time"))
            now = int(time())
            firebase = claims.get("firebase")
            if (type(uid) is not str or not _UID.fullmatch(uid) or uid != sub
                    or claims.get("aud") != PROJECT or claims.get("iss") != ISSUER
                    or claims.get("email_verified") is not True
                    or any(type(stamp) is not int for stamp in (issued, expiry, signed_in))
                    or not 0 < signed_in <= issued <= now < expiry
                    or type(firebase) is not dict or "tenant" in firebase):
                raise ValueError
            # Pass only the verified claims required for #188 identity/expiry checks.
            return {key: claims[key] for key in ("uid", "sub", "aud", "iss", "email_verified", "iat", "exp", "auth_time")}
        except Exception:
            raise PermissionError("Firebase verification unavailable") from None
    return verify_token
