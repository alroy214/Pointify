"""Trusted V2 renderer entry point. No client file uploads and no public writes."""
from datetime import datetime, timezone
from hashlib import sha256
from hmac import compare_digest
from io import BytesIO
import json
import os
from pathlib import Path
import re

from PIL import Image

from bridge_receipt import MAX_TRUSTED_REQUEST, receipt_digest
from firestore_claim import _int, _str
from firestore_server import Firestore, native_erasure_writer_paths, native_erasure_row_is_absent
from pointify_sprite_renderer import PointifySpriteRenderer
from publication_limits import LimitReached
from read_recipe_slot import claim_owned_recipe_slot, read_owned_recipe_slot
from render_recipe import render_recipe_v2

PREVIEW_PROJECT = "pointify-community-preview"
WORKER_PATH = "/v2/community/expert/worker"
MAX_BODY = MAX_TRUSTED_REQUEST
MAX_RESULT = 262_144


class PreviewFirestore:
    """The live transport is pinned to the non-production project and admin OAuth."""
    def __init__(self, oauth_token):
        self.client = Firestore(PREVIEW_PROJECT, oauth_token=oauth_token)

    def path(self, path):
        return self.client.path(tuple(path.split("/")))

    def request(self, operation, body):
        return self.client.request("POST", ":" + operation, body)


def _check_pilot(db, uid):
    names = [db.path("config/community"), db.path("config/expertRecipeQueue")]
    records = db.request("batchGet", {"documents": names})
    found = {row["found"]["name"]: row["found"]["fields"] for row in records if "found" in row}
    community, queue = (found.get(name, {}) for name in names)
    truth = {"booleanValue": True}
    pilots = queue.get("pilotUids", {}).get("arrayValue", {}).get("values", [])
    return (community.get("enabled") == truth and community.get("writesEnabled") == truth
            and queue.get("enabled") == truth
            and (queue.get("verifiedUsersEnabled") == truth
                 or (1 <= len(pilots) <= 10 and {"stringValue": uid} in pilots)))


def _finish(db, uid, job_id, provider, generation, receipt, rendered, kind, clock):
    """Commit exact review bytes to an admin-owned private record, fenced by lease and receipt."""
    owner = sha256(uid.encode()).hexdigest()
    ident = f"{owner}-{job_id}"
    job = db.path(f"expertV2TrustedJobs/{ident}")
    review = db.path(f"expertV2PrivateReviews/{ident}")
    erasures = [db.path("/".join(path)) for path in native_erasure_writer_paths(uid)]
    mime = "image/gif" if kind else "image/png"
    payload = rendered.payload
    if not 0 < len(payload) <= MAX_RESULT:
        raise ValueError("invalid review size")
    with Image.open(BytesIO(payload)) as image:
        if image.size != (18, 18) or image.format != ("GIF" if kind else "PNG"):
            raise ValueError("unexpected rendered media")
    digest = sha256(payload).hexdigest()
    from firestore_server import Timestamp, fields as encode_fields
    created = Timestamp(clock().astimezone(timezone.utc).isoformat().replace('+00:00', 'Z'))
    values = encode_fields(dict(ownerUid=uid, sha256=digest, mime=mime, payload=payload, createdAt=created,
                                hotspotX=rendered.hotspot_x, hotspotY=rendered.hotspot_y))
    txn = db.request("beginTransaction", {})["transaction"]
    committed = False
    try:
        names = [job, receipt[0], review, *erasures]
        rows = db.request("batchGet", {"documents": names, "transaction": txn})
        if not all(native_erasure_row_is_absent(rows, name) for name in erasures):
            raise PermissionError("owner writer unavailable")
        data = {row["found"]["name"]: row["found"] for row in rows if "found" in row}
        state = data.get(job, {}).get("fields", {})
        if (_str(state, "status") != "claimed" or _str(state, "provider") != provider
                or _int(state, "generation") != generation
                or _int(state, "expiresAt") <= int(clock().timestamp())
                or data.get(receipt[0], {}).get("updateTime") != receipt[1]
                or review in data):
            raise ValueError("stale or superseded render result")
        after = dict(state, status={"stringValue": "ready"}, reviewSha256={"stringValue": digest})
        db.request("commit", {"transaction": txn, "writes": [
            {"update": {"name": job, "fields": after}},
            {"update": {"name": review, "fields": values}, "currentDocument": {"exists": False}},
        ]})
        committed = True
    finally:
        if not committed:
            try:
                db.request("rollback", {"transaction": txn})
            except Exception:
                pass
    return digest


def make_wsgi(db, engine, dispatcher_key, *, clock=lambda: datetime.now(timezone.utc),
              approved=_check_pilot):
    if type(dispatcher_key) is not str or len(dispatcher_key) < 32 or not dispatcher_key.isascii():
        raise ValueError("trusted dispatcher key required")
    expected = ("Bearer " + dispatcher_key).encode("ascii")

    def response(start, status, payload):
        body = json.dumps(payload, separators=(",", ":")).encode()
        start(status, [("Content-Type", "application/json"), ("Content-Length", str(len(body))),
                       ("Cache-Control", "no-store")])
        return [body]

    def app(env, start):
        path, method = env.get("PATH_INFO"), env.get("REQUEST_METHOD")
        if path == "/healthz" and method == "GET":
            return response(start, "200 OK", {"ready": True})
        if path != WORKER_PATH or method != "POST":
            return response(start, "404 Not Found", {"status": "not_found"})
        bearer = str(env.get("HTTP_AUTHORIZATION", "")).encode("ascii", "replace")
        role = env.get("pointify.host_role")
        if role not in ("primary", "backup") or not compare_digest(bearer, expected):
            return response(start, "403 Forbidden", {"status": "forbidden"})
        return execute(env, start, role)

    def execute(env, start, role):
        try:
            uid, slot, binding = _request(env)
            if not approved(db, uid):
                return response(start, "403 Forbidden", {"status": "forbidden"})
            now = clock()
            observed_job, _, receipt = read_owned_recipe_slot(db, uid, slot, now)
            if binding is not None and (role != "primary" or not compare_digest(binding[0], observed_job)
                    or not compare_digest(binding[1], receipt_digest(receipt))):
                raise ValueError("stale trusted provider receipt")
            expected_receipt = env.get("pointify.expected_receipt")
            if expected_receipt is not None and expected_receipt != receipt:
                raise ValueError("recipe changed between dispatch and claim")
            job, recipe, route = claim_owned_recipe_slot(
                db, uid=uid, slot=slot, now=now, verified_email=True,
                primary_available=role == "primary", backup_ready=role == "backup",
                expected_receipt=receipt,
            )
            if route.reservation is None:
                return response(start, "202 Accepted", {"status": route.route.value})
            if route.reservation.provider.value != role:
                raise ValueError("renderer did not receive its assigned provider")
            if route.generation not in (1, 2):
                raise ValueError("missing render lease")
            rendered = render_recipe_v2(engine, recipe)
            digest = _finish(db, uid, job, role, route.generation, receipt,
                             rendered, recipe["format"], clock)
            return response(start, "200 OK", {"status": "ready_for_review", "sha256": digest})
        except PermissionError:
            return response(start, "403 Forbidden", {"status": "forbidden"})
        except LimitReached:
            return response(start, "429 Too Many Requests", {"status": "capacity"})
        except (ValueError, LookupError):
            return response(start, "400 Bad Request", {"status": "invalid_or_stale"})
        except Exception:
            return response(start, "503 Service Unavailable", {"status": "unavailable"})

    return app


def _request(env):
    if env.get("CONTENT_TYPE", "").split(";", 1)[0] != "application/json":
        raise ValueError("expected JSON")
    length = int(env.get("CONTENT_LENGTH", "0"))
    if not 1 <= length <= MAX_BODY:
        raise ValueError("invalid body length")
    def strict_pairs(pairs):
        data = dict(pairs)
        if len(data) != len(pairs):
            raise ValueError("repeated request key")
        return data
    request = json.loads(env["wsgi.input"].read(length), object_pairs_hook=strict_pairs)
    if type(request) is not dict or request.keys() not in (
            {"uid", "slot"}, {"uid", "slot", "jobId", "receiptDigest"}):
        raise ValueError("unexpected request fields")
    uid, slot = request["uid"], request["slot"]
    if type(uid) is not str or re.fullmatch(r"[A-Za-z0-9_-]{1,128}", uid) is None:
        raise ValueError("unexpected user identifier")
    if type(slot) is not int or not 1 <= slot <= 10:
        raise ValueError("unexpected slot identifier")
    binding = None
    if "jobId" in request:
        binding = request["jobId"], request["receiptDigest"]
        if any(type(value) is not str or re.fullmatch(r"[0-9a-f]{64}", value) is None
               for value in binding):
            raise ValueError("invalid trusted receipt binding")
    return uid, slot, binding


def create_wsgi(oauth_token=None):
    """Load a deployed Preview's external credentials and exact native assets or fail closed."""
    if (os.environ.get("GOOGLE_CLOUD_PROJECT") != PREVIEW_PROJECT
            or os.environ.get("POINTIFY_WORKER_ENABLED") != "1"
            or os.environ.get("FIRESTORE_EMULATOR_HOST")):
        raise RuntimeError("Pointify Preview worker is not configured")
    if oauth_token is None:
        import google.auth
        from google.auth.transport.requests import Request
        from threading import Lock
        credentials, _ = google.auth.default(scopes=("https://www.googleapis.com/auth/datastore",))
        lock = Lock()

        def oauth_token():
            with lock:
                if not credentials.valid:
                    credentials.refresh(Request())
                return credentials.token

    assets = Path(__file__).parent / "verified_assets"
    renderer = PointifySpriteRenderer(assets, assets / "pointify-mp1.so")
    return make_wsgi(PreviewFirestore(oauth_token), renderer, os.environ["POINTIFY_DISPATCHER_KEY"])
