"""WSGI boundary for production wiring after authorization; no secrets or app initialization."""
from base64 import b64encode
import json
import re

from expert_media_ingest import Principal, Reject, require
from expert_recipe import MAX_WIRE_BYTES
from firestore_server import FirestoreError

BASE = "/v1/community/expert/"
OPERATIONS = frozenset(("catalog", "my-catalog", "generate", "preview", "publish", "hide", "cancel"))
JWT = re.compile(r"[A-Za-z0-9_-]{1,3072}\.[A-Za-z0-9_-]{1,4096}\.[A-Za-z0-9_-]{1,2048}")


def firebase_verifier(app):
    # Imported only by a separately configured trusted deployment; direct emulator tests
    # supply a fixture verifier to avoid claiming live Firebase Auth verification.
    from firebase_admin import auth
    return lambda token: auth.verify_id_token(token, app=app, check_revoked=True)


def strict_body(raw, expected, optional=frozenset()):
    def parse(pairs):
        fields = dict(pairs)
        require(len(fields) == len(pairs), "duplicate request field")
        return fields

    try:
        body = json.loads(raw.decode("ascii"), object_pairs_hook=parse)
    except (UnicodeError, json.JSONDecodeError, RecursionError):
        raise Reject("invalid JSON") from None
    require(type(body) is dict and expected.issubset(body) and not (body.keys() - expected - optional),
            "invalid request fields")
    return body


def wire_review(review):
    media = review.media
    return {"receipt": review.receipt, "designId": review.design_id, "expiresAt": review.expires.value,
            "media": (media | {"payload": b64encode(media["payload"]).decode("ascii")})}


def create_gateway(publisher, catalog, verify_id_token):
    require(callable(verify_id_token), "Firebase verifier required")

    def identity(env, *, optional=False):
        header = env.get("HTTP_AUTHORIZATION", "")
        if not header and optional:
            return None
        if not header.startswith("Bearer ") or not JWT.fullmatch(header[7:]):
            raise PermissionError
        try:
            claims = verify_id_token(header[7:])
        except Exception:
            raise PermissionError from None
        if type(claims) is not dict or type(claims.get("uid")) is not str:
            raise PermissionError
        return Principal(claims["uid"], claims.get("email_verified") is True)

    def handle(env):
        path = env.get("PATH_INFO", "")
        op = path[len(BASE):] if path.startswith(BASE) else ""
        if op not in OPERATIONS:
            return "404 Not Found", {"error": "not-found"}
        if env.get("REQUEST_METHOD", "") != "POST":
            return "405 Method Not Allowed", {"error": "use-post"}
        actor = identity(env, optional=op == "catalog")
        require(env.get("CONTENT_TYPE", "").split(";")[0].strip().lower() == "application/json",
                "expected JSON")
        length = env.get("CONTENT_LENGTH", "")
        require(type(length) is str and bool(re.fullmatch(r"\d{1,4}", length)), "invalid body length")
        length = int(length)
        require(0 < length <= (MAX_WIRE_BYTES if op == "generate" else 1024), "body too large")
        body = env["wsgi.input"].read(length)
        require(len(body) == length, "incomplete body")
        if op == "catalog":
            args = strict_body(body, {"order", "limit"}, {"category", "cursor"})
            for name in ("category", "cursor"):
                require(name not in args or type(args[name]) is str, "invalid optional field")
            result = catalog.page(**args, viewer=actor)
        elif op == "my-catalog":
            if actor.email_verified is not True:
                raise PermissionError
            args = strict_body(body, {"limit"}, {"cursor"})
            require("cursor" not in args or type(args["cursor"]) is str, "invalid owner cursor")
            result = catalog.my_page(actor, **args)
        elif op == "generate":
            result = wire_review(publisher.generate(actor, wire=body))
        elif op == "preview":
            result = wire_review(publisher.preview(actor, **strict_body(body, {"receipt"})))
        elif op == "publish":
            a = strict_body(body, {"receipt", "reviewedSha256", "confirmed"})
            result = {"designId": publisher.publish(actor, receipt=a["receipt"],
                                                   reviewed_sha256=a["reviewedSha256"], confirmed=a["confirmed"])}
        elif op == "cancel":
            publisher.cancel(actor, **strict_body(body, {"receipt"}))
            result = {"cancelled": True}
        else:
            result = {"designId": publisher.hide(actor, **strict_body(body, {"slot", "confirmed"}))}
        return "200 OK", result

    def gateway(env, start_response):
        try:
            status, result = handle(env)
        except PermissionError:
            status, result = "401 Unauthorized", {"error": "authentication-required"}
        except Reject:
            status, result = "409 Conflict", {"error": "expert-request-rejected"}
        except (FirestoreError, OSError):
            status, result = "503 Service Unavailable", {"error": "expert-temporarily-unavailable"}
        except Exception:
            status, result = "500 Internal Server Error", {"error": "expert-operation-failed"}
        payload = json.dumps(result, separators=(",", ":"), allow_nan=False).encode()
        start_response(status, [("Content-Type", "application/json"), ("Cache-Control", "no-store"),
                                ("Content-Length", str(len(payload))), ("X-Content-Type-Options", "nosniff")])
        return [payload]
    return gateway
