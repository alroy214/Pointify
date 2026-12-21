"""Unmounted Preview hide/restore request contract. No credential or app-policy provider."""
from dataclasses import dataclass
import json
import os
import re

from vector_account_visibility import MAX_REVISION, VisibilityUnavailable, change_visibility, read_visibility

PROJECT = "pointify-community-preview"
DEMO = "demo-pointify-visibility"
ROUTE = "/v2/community/account/visibility"
_ISSUER = "https://securetoken.google.com/" + PROJECT
_UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_REV = re.compile(r"0|[1-9][0-9]{0,18}")
_CRED = re.compile(r"[A-Za-z0-9._-]{1,8192}")


@dataclass(frozen=True, slots=True)
class Principal:
    uid: str
    project: str


def _reply(start, code, data):
    wire = json.dumps(data, separators=(",", ":")).encode("utf-8")
    start(code, [("Content-Type", "application/json"), ("Cache-Control", "no-store"),
                 ("Content-Length", str(len(wire))), ("X-Content-Type-Options", "nosniff")])
    return [wire]


def _owner(env, verify_firebase, verify_app):
    auth = env.get("HTTP_AUTHORIZATION")
    proof = env.get("HTTP_X_POINTIFY_APP_PROOF")
    if (type(auth) is not str or not auth.startswith("Bearer ") or not _CRED.fullmatch(auth[7:])
            or type(proof) is not str or not _CRED.fullmatch(proof)):
        raise PermissionError
    try:
        claims = verify_firebase(auth[7:])
        if type(claims) is not dict or claims.get("aud") != PROJECT or claims.get("iss") != _ISSUER:
            raise PermissionError
        uid = claims.get("sub")
        if (type(uid) is not str or not _UID.fullmatch(uid)
                or claims.get("uid") != uid or claims.get("email_verified") is not True):
            raise PermissionError
        principal = Principal(uid, PROJECT)
        # A fixed client package header, API key or supplied UID is not proof.
        # A future injected server policy must verify the proof for this actor.
        if verify_app(proof, principal) is not True:
            raise PermissionError
        return principal
    except Exception:
        raise PermissionError from None


def _body(env):
    ct = env.get("CONTENT_TYPE")
    length = env.get("CONTENT_LENGTH")
    if (ct != "application/json" or type(length) is not str
            or not re.fullmatch(r"[1-9][0-9]{0,2}", length) or not 1 <= int(length) <= 128):
        raise ValueError
    data = env["wsgi.input"].read(int(length))
    if len(data) != int(length):
        raise ValueError

    def unique(items):
        keys = dict(items)
        if len(keys) != len(items):
            raise ValueError
        return keys

    data = json.loads(data.decode("ascii"), object_pairs_hook=unique)
    if (type(data) is not dict or data.keys() != {"hidden", "expectedRevision"}
            or type(data["hidden"]) is not bool):
        raise ValueError
    revision = data["expectedRevision"]
    if type(revision) is not str or not _REV.fullmatch(revision) or int(revision) > MAX_REVISION:
        raise ValueError
    return data["hidden"], int(revision)


def visibility_wsgi(db, *, verify_firebase=None, verify_app=None, prove_attribution=None, demo=False):
    """Caller-supplied providers are trusted server dependencies, never request input.

    verify_firebase verifies issuer/audience/signature/validity/revocation and
    returns its verified claims. App proof policy is independent and deliberately
    unconfigured; neither token alone suffices. prove_attribution runs in the
    visibility transaction and must attest reconciled legacy ownership in both
    Preview read providers. This function is not plugged into any existing app.
    """
    emulator = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    demo_ok = demo is True and re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", emulator) and (
        getattr(db, "url", None) == f"http://{emulator}/v1/projects/{DEMO}/databases/(default)/documents"
    )
    preview_ok = demo is False and not emulator and not os.getenv("FIREBASE_AUTH_EMULATOR_HOST") and (
        getattr(db, "url", None) == f"https://firestore.googleapis.com/v1/projects/{PROJECT}/databases/(default)/documents"
    )
    available = bool(demo_ok or preview_ok) and all(callable(p) for p in (
        verify_firebase, verify_app, prove_attribution,
    ))

    def ready(store, txn, uid):
        try:
            policy, = store.read(txn, ("config", "expertRecipeQueue"), mask=["requireAttributedPublicMedia"])
        except (KeyError, TypeError):
            return False
        return bool(policy and policy.fields.get("requireAttributedPublicMedia") is True
                    and prove_attribution(store, txn, uid) is True)

    def app(env, start):
        if env.get("PATH_INFO") != ROUTE:
            return _reply(start, "404 Not Found", {"error": "not_found"})
        method = env.get("REQUEST_METHOD")
        if method not in ("GET", "POST"):
            return _reply(start, "405 Method Not Allowed", {"error": "invalid_method"})
        if not available:
            return _reply(start, "503 Service Unavailable", {"error": "visibility_unavailable"})
        try:
            if env.get("QUERY_STRING", "") or env.get("HTTP_TRANSFER_ENCODING") or env.get("HTTP_CONTENT_ENCODING"):
                raise ValueError
            actor = _owner(env, verify_firebase, verify_app)
            args = dict(verified_uid=actor.uid, email_verified=True, require_ready=ready)
            if method == "GET":
                if env.get("CONTENT_LENGTH", "0") not in ("", "0"):
                    raise ValueError
                result = read_visibility(db, **args)
            else:
                hidden, revision = _body(env)
                result = change_visibility(db, **args, hidden=hidden, expected_revision=revision)
            return _reply(start, "200 OK", {"hidden": result["state"] == "hidden", "revision": str(result["revision"])})
        except PermissionError:
            return _reply(start, "403 Forbidden", {"error": "verification_required"})
        except (ValueError, KeyError, TypeError, UnicodeError):
            return _reply(start, "400 Bad Request", {"error": "invalid_request"})
        except VisibilityUnavailable:
            return _reply(start, "409 Conflict", {"error": "visibility_unavailable"})
        except Exception:
            return _reply(start, "503 Service Unavailable", {"error": "visibility_unavailable"})

    return app
