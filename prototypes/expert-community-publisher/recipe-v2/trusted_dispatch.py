"""Android-triggered dispatch to one fixed Preview worker. No provider credentials in Android."""
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import json
import re

from protected_primary import PrimaryUnavailable
from publication_gateway import BASE, Denied, Unavailable, _policy, _principal, _read
from read_recipe_slot import read_owned_recipe_slot

DISPATCH = re.compile(BASE + r"slots/(10|[1-9])/(dispatch|dispatch-exact-v1)")
WORKER_PATH = BASE + "worker"
TRUST_CONFIG = "config/expertRecipeQueue"
EXPECTED_JOB_ENV = "HTTP_X_POINTIFY_EXPECTED_JOB"
EXPECTED_JOB = re.compile(r"[0-9a-f]{64}")


def _decision(state, *, owner, role, paused, now):
    if state is None:
        if role == "primary":
            return "queued" if paused else "dispatch"
        return "dispatch" if paused else "wait_for_primary"
    if state.get("owner") != owner:
        raise Unavailable()
    status, route = state.get("status"), state.get("route")
    if status == "queued" and route == "backup_queued":
        return "dispatch" if role == "backup" else "backup_queued"
    if status in ("ready", "published"):
        return "ready_for_review" if status == "ready" else status
    if status == "claimed":
        provider, generation, expires = (state.get(k) for k in ("provider", "generation", "expiresAt"))
        expected_route = {"primary": "new", "backup": "backup_queued"}.get(provider)
        if (type(generation) is not int or generation not in (1, 2)
                or type(expires) is not int or expires <= 0
                or expected_route is None or route != expected_route
                or provider == "primary" and generation != 1):
            raise Unavailable()
        if expires > int(now.timestamp()):
            return "rendering"
        if provider == "backup":
            return "expired"
        return "dispatch" if role == "backup" else "backup_queued"
    raise Unavailable()


def make_dispatch_wsgi(db, verify_firebase, worker, *, role, dispatcher_key,
                       clock=lambda: datetime.now(timezone.utc), primary_bridge=None):
    """Bind to one host role. Only send an authenticated owner, slot and exact receipt."""
    if role not in ("primary", "backup"):
        raise ValueError("expected configured Preview host role")
    if type(dispatcher_key) is not str or len(dispatcher_key) < 32 or not dispatcher_key.isascii():
        raise ValueError("expected server-only dispatcher key")

    def reply(start, status, payload):
        body = json.dumps(payload, separators=(",", ":")).encode()
        headers = [("Content-Type", "application/json"), ("Cache-Control", "no-store"),
                   ("Content-Length", str(len(body))), ("X-Content-Type-Options", "nosniff")]
        start(status, headers)
        return [body]

    def app(env, start):
        match = DISPATCH.fullmatch(env.get("PATH_INFO", ""))
        if match is None or env.get("REQUEST_METHOD") != "POST":
            return reply(start, "404 Not Found", {"status": "not_found"})
        if (env.get("CONTENT_LENGTH") not in (None, "", "0") or env.get("QUERY_STRING", "")
                or env.get("HTTP_TRANSFER_ENCODING")):
            return reply(start, "400 Bad Request", {"status": "invalid_request"})
        expected_job = env.get(EXPECTED_JOB_ENV)
        if match[2] == "dispatch-exact-v1" and EXPECTED_JOB_ENV not in env:
            return reply(start, "400 Bad Request", {"status": "invalid_request"})
        if EXPECTED_JOB_ENV in env and (
                type(expected_job) is not str or EXPECTED_JOB.fullmatch(expected_job) is None):
            return reply(start, "400 Bad Request", {"status": "invalid_request"})
        try:
            uid = _principal(env, verify_firebase)
            c, e = _read(db, ("config/community", TRUST_CONFIG))
            _policy(c, e, uid, write=True)
            now, slot = clock(), int(match[1])
            job_id, _, receipt = read_owned_recipe_slot(db, uid, slot, now)
            if expected_job is not None and expected_job != job_id:
                return reply(start, "412 Precondition Failed", {"status": "stale_receipt"})
            owner = sha256(uid.encode()).hexdigest()
            path = f"expertV2TrustedJobs/{owner}-{job_id}"
            state, = _read(db, (path,))
            paused = e.get("primaryDispatchPaused") is True
            decision = _decision(state, owner=owner, role=role, paused=paused, now=now)
            if decision == "wait_for_primary" and role == "backup" and primary_bridge is not None:
                code, decision = _run_primary(
                    db, primary_bridge, path, owner, uid, slot, job_id, receipt, clock)
                if decision != "dispatch":
                    return reply(start, code, {"jobId": job_id, "status": decision})
            if decision != "dispatch":
                code = "503 Service Unavailable" if decision == "queued" else "202 Accepted"
                return reply(start, code, {"jobId": job_id, "status": decision})
            code, state = _invoke(worker, dispatcher_key, role, uid, slot, receipt)
            return reply(start, code, {"jobId": job_id, "status": state})
        except Denied:
            return reply(start, "403 Forbidden", {"status": "forbidden"})
        except (LookupError, Unavailable):
            return reply(start, "404 Not Found", {"status": "not_found"})
        except Exception:
            return reply(start, "503 Service Unavailable", {"status": "unavailable"})
    return app


def _run_primary(db, primary, path, owner, uid, slot, job, receipt, clock):
    try:
        code, reported = primary(uid, slot, job, receipt)
    except PrimaryUnavailable:
        code, reported = "503 Service Unavailable", "unavailable"
    if reported not in ("backup_queued", "unavailable"):
        return code, "rendering" if reported == "new" else reported
    # Response status is not failover authority. Re-read the trusted job and
    # retain the original receipt asserted by the worker transaction.
    observed, = _read(db, (path,))
    decision = _decision(observed, owner=owner, role="backup", paused=False, now=clock())
    if decision == "dispatch":
        return "202 Accepted", decision
    if decision == "wait_for_primary":
        return "503 Service Unavailable", "unavailable"
    return "202 Accepted", decision


def _invoke(worker, key, role, uid, slot, receipt):
    body = json.dumps({"uid": uid, "slot": slot}, separators=(",", ":")).encode()
    # Build a fresh internal WSGI envelope. Neither a client's Firebase bearer,
    # host/proxy headers nor writable route hints can reach the worker.
    internal = {"PATH_INFO": WORKER_PATH, "REQUEST_METHOD": "POST",
                "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(body)),
                "HTTP_AUTHORIZATION": "Bearer " + key, "wsgi.input": BytesIO(body),
                "pointify.host_role": role, "pointify.expected_receipt": receipt}
    status = []
    result = worker(internal, lambda code, headers, exc_info=None: status.append(code))
    try:
        data = bytearray()
        for block in result:
            if type(block) is not bytes or len(data) + len(block) > 1024:
                raise Unavailable()
            data.extend(block)
        payload = json.loads(data)
    finally:
        if hasattr(result, "close"):
            result.close()
    if len(status) != 1 or type(payload) is not dict:
        raise Unavailable()
    mapped = {
        "200 OK": {"ready_for_review"},
        "202 Accepted": {"new", "backup_queued"},
        "400 Bad Request": {"invalid_or_stale"},
        "403 Forbidden": {"forbidden"},
        "429 Too Many Requests": {"capacity"},
        "503 Service Unavailable": {"unavailable"},
    }
    reported = payload.get("status")
    if type(reported) is not str or reported not in mapped.get(status[0], ()):
        raise Unavailable()
    if reported == "new":
        reported = "rendering"
    return status[0], reported
