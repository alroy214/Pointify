"""Source-only, dormant synthetic Render edge framing probe.

Not mounted. Future separately approved activation would wrap only the existing
current_regular_review target inside create_render_wsgi's unchanged bounded
library lane. The public marker below is NOT a credential. It can only receive
constant synthetic bytes, never authenticate a real request or access data.
"""
import json
import re
from threading import Lock
from time import monotonic, time

from regular_gallery_github_read import _reply

ROUTE = "/api/expert/v2/gallery/current-regular-review"
# Public harmless synthetic input; never use real wire, OIDC, or personal data.
PUBLIC_TOKEN = "pointify-synthetic-edge-probe-v1"
BODY = json.dumps({"edgeProbe": "pointify-render-regular-review-framing-v1",
                   "padding": "x" * 384}, separators=(",", ":"), sort_keys=True).encode("ascii")
FLAG = "POINTIFY_RENDER_REVIEW_EDGE_PROBE_V1"
COMMIT = "POINTIFY_RENDER_REVIEW_EDGE_PROBE_COMMIT"
UNTIL = "POINTIFY_RENDER_REVIEW_EDGE_PROBE_UNTIL"
MAX_SECONDS = 600
_SCOPE = {"RENDER": "true", "RENDER_SERVICE_ID": "srv-dcdmtdnlot8c73926ue0",
          "RENDER_EXTERNAL_URL": "https://pointify-expert-preview-backup.onrender.com"}


def configure_review_edge_probe(normal, env, *, preview_enabled=False, review_enabled=False,
                                clock=time, elapsed=monotonic):
    """Return original target by default. No credentials, DB, or network here.

    Future activation must pin the reviewed deployment SHA and a short absolute
    expiry. One successful-shape attempt per process (even if body is wrong),
    not durable across restart; do not restart/re-arm or retry. Immediately
    remove the flag and restore original deployment after one operator request.
    """
    if (not callable(normal) or preview_enabled is not True or review_enabled is not True
            or env.get(FLAG) != "1" or any(env.get(k) != v for k, v in _SCOPE.items())):
        return normal
    revision, expiry = env.get("RENDER_GIT_COMMIT"), env.get(UNTIL)
    if (type(revision) is not str or re.fullmatch(r"[a-f0-9]{40}", revision) is None
            or env.get(COMMIT) != revision or type(expiry) is not str
            or re.fullmatch(r"[0-9]{10}", expiry) is None):
        return normal
    expiry = int(expiry)
    remaining = expiry - clock()
    if not 0 < remaining <= MAX_SECONDS:
        return normal
    monotonic_deadline = elapsed() + remaining
    lock, consumed = Lock(), False

    def probe_or_normal(request, start):
        nonlocal consumed
        # Unrelated requests, especially real authorized gallery requests, still
        # enter the same original WSGI target with completely untouched input.
        if (request.get("PATH_INFO") != ROUTE
                or request.get("HTTP_AUTHORIZATION") != "Bearer " + PUBLIC_TOKEN):
            return normal(request, start)
        # Never forward this synthetic lane to the real protected receiver,
        # even on expiry or malformed input. The token grants no authority.
        if (request.get("REQUEST_METHOD") != "POST" or request.get("QUERY_STRING") not in (None, "")
                or request.get("CONTENT_TYPE") != "application/json"
                or request.get("HTTP_ACCEPT") != "application/json"
                or request.get("HTTP_CACHE_CONTROL") != "no-store"
                or request.get("CONTENT_LENGTH") != str(len(BODY))
                or request.get("HTTP_TRANSFER_ENCODING") or request.get("HTTP_CONTENT_ENCODING")):
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        with lock:
            if consumed or clock() >= expiry or elapsed() >= monotonic_deadline:
                return _reply(start, "404 Not Found", {"status": "not_found"})
            consumed = True
        try:
            payload = request["wsgi.input"].read(len(BODY))
        except Exception:
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        if type(payload) is not bytes or payload != BODY:
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        if clock() >= expiry or elapsed() >= monotonic_deadline:
            return _reply(start, "404 Not Found", {"status": "not_found"})
        # Identical status, helper, headers and bytes as the real begun reply.
        return _reply(start, "200 OK", {"status": "recorded"})

    return probe_or_normal
