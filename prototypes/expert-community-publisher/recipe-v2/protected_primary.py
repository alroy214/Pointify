"""Send only trusted, receipt-bound compute instructions to one protected Vercel deployment."""
from http.client import HTTPException, HTTPSConnection
import json
import os
import re

from bridge_receipt import MAX_TRUSTED_REQUEST, receipt_digest

HOST_ORIGIN = re.compile(r"https://([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.vercel\.app)")
HEX = re.compile(r"[0-9a-f]{64}")
SECRET = re.compile(r"[A-Za-z0-9._~-]{32,256}")
OWNER = re.compile(r"[A-Za-z0-9_-]{1,128}")
REPLIES = {
    (200, "ready_for_review"): "200 OK",
    (202, "new"): "202 Accepted",
    (202, "backup_queued"): "202 Accepted",
    (400, "invalid_or_stale"): "400 Bad Request",
    (403, "forbidden"): "403 Forbidden",
    (429, "capacity"): "429 Too Many Requests",
    (503, "unavailable"): "503 Service Unavailable",
}


class PrimaryUnavailable(Exception):
    """No trustworthy response. This must not authorize a backup claim by itself."""


class ProtectedPrimary:
    def __init__(self, origin, automation, worker, *, connection=HTTPSConnection):
        host = HOST_ORIGIN.fullmatch(origin) if type(origin) is str else None
        if (host is None or type(automation) is not str or SECRET.fullmatch(automation) is None
                or type(worker) is not str or SECRET.fullmatch(worker) is None or automation == worker):
            raise ValueError("separate credentials and one exact Preview Vercel origin required")
        self._host = host[1]
        self._automation, self._worker = automation, worker
        self._connection = connection

    def __call__(self, uid, slot, job_id, receipt):
        if (type(uid) is not str or OWNER.fullmatch(uid) is None or type(slot) is not int
                or not 1 <= slot <= 10 or type(job_id) is not str or HEX.fullmatch(job_id) is None):
            raise ValueError("invalid trusted dispatch parameters")
        body = json.dumps({"uid": uid, "slot": slot, "jobId": job_id,
                           "receiptDigest": receipt_digest(receipt)}, separators=(",", ":")).encode()
        if not 1 <= len(body) <= MAX_TRUSTED_REQUEST:
            raise ValueError("unexpected trusted request size")
        connection = self._connection(self._host, timeout=40)
        try:
            # HTTPSConnection validates TLS and never follows redirects.
            connection.request("POST", "/api/expert", body=body, headers={
                "Content-Type": "application/json", "Accept": "application/json",
                "Authorization": "Bearer " + self._worker,
                "x-vercel-protection-bypass": self._automation,
            })
            response = connection.getresponse()
            if response.status not in {200, 202, 400, 403, 429, 503}:
                raise PrimaryUnavailable()
            if response.headers.get_all("Content-Type") != ["application/json"]:
                raise PrimaryUnavailable()
            data = response.read(1025)
            if not 1 <= len(data) <= 1024:
                raise PrimaryUnavailable()
            def unique(pairs):
                parsed = dict(pairs)
                if len(parsed) != len(pairs):
                    raise ValueError("repeated response field")
                return parsed
            payload = json.loads(data, object_pairs_hook=unique)
            if type(payload) is not dict or type(payload.get("status")) is not str:
                raise PrimaryUnavailable()
            key = response.status, payload["status"]
            if key not in REPLIES:
                raise PrimaryUnavailable()
            return REPLIES[key], payload["status"]
        except (HTTPException, OSError, UnicodeError, ValueError):
            raise PrimaryUnavailable() from None
        finally:
            connection.close()


def preview_primary_bridge():
    """Operator-owned Render settings only. The opt-in is independent of the worker/public gates."""
    if os.getenv("POINTIFY_VERCEL_BRIDGE_ENABLED") != "1":
        return None
    if (os.getenv("RENDER") != "true" or os.getenv("GOOGLE_CLOUD_PROJECT") != "pointify-community-preview"
            or os.getenv("POINTIFY_WORKER_ENABLED") != "1" or os.getenv("POINTIFY_V2_PUBLICATION_API") != "1"
            or os.getenv("FIRESTORE_EMULATOR_HOST") or os.getenv("FIREBASE_AUTH_EMULATOR_HOST")):
        raise ValueError("Render Preview bridge configuration unavailable")
    return ProtectedPrimary(os.environ["POINTIFY_VERCEL_PREVIEW_ORIGIN"],
                            os.environ["POINTIFY_VERCEL_AUTOMATION_BYPASS"],
                            os.environ["POINTIFY_VERCEL_PRIMARY_WORKER_KEY"])
