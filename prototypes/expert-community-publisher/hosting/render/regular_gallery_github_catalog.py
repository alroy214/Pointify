"""Protected fixed-quantity gallery read. Never exposes a database query grant."""
from base64 import b64encode
from datetime import datetime, timezone
import logging
from threading import Lock
from time import monotonic

from firebase_library_exact_top import TOP, _public_proof, review_exact_public_top_three_snapshot
from firebase_library_source_snapshot import PREFIX
from expert_media_ingest import MAX_BYTES
from regular_gallery_github_read import REPOSITORY, REPOSITORY_ID, _FixedGithubKeys, _REQUIRED, _reply, _verify

ROUTE = "/api/expert/v2/gallery/top-three-snapshot"
AUDIENCE = "urn:pointify:render:preview:gallery-top-three:v1"
# Reserved source contract only. Existing per-item protected environment is NOT this authority.
ENVIRONMENT = "pointify-preview-gallery-top-three-readonly"
REPOSITORY_OWNER_ID = "31711733"
_owner, _repo = REPOSITORY.split("/", 1)
# GitHub's immutable default subject for repositories created after July 15, 2026.
CLAIMS = _REQUIRED | {
    "environment": ENVIRONMENT,
    "repository_owner_id": REPOSITORY_OWNER_ID,
    "sub": f"repo:{_owner}@{REPOSITORY_OWNER_ID}/{_repo}@{REPOSITORY_ID}:environment:{ENVIRONMENT}",
}
MAX_EXACT_PROFILE = 360_000


_AUTH_PHASES = frozenset({"header", "jwks", "key", "signature", "issuer",
                          "audience", "time", "payload", "claims"})
_AUTH_FIELDS = frozenset(CLAIMS) | {"job_workflow_ref"}
_auth_log_lock = Lock()
_auth_log_last = {}


def _log_catalog_denial(phase, fields):
    if phase not in _AUTH_PHASES:
        return
    with _auth_log_lock:
        now = monotonic()
        if now - _auth_log_last.get(phase, float("-inf")) < 60:
            return
        _auth_log_last[phase] = now
    # Only authored fixed reason/field names. No claims, credential, exception, or URL values.
    names = ",".join(sorted(_AUTH_FIELDS.intersection(fields))) if phase == "claims" else "-"
    logging.getLogger("gunicorn.error").warning("catalog-auth-denied phase=%s fields=%s", phase, names or "-")


def _public_record(snapshot):
    proof = _public_proof(snapshot)
    if len(snapshot.items) > TOP:
        raise ValueError("outside snapshot capacity")
    items = []
    for item in snapshot.items:
        if not 1 <= len(item.png) <= MAX_BYTES or not 1 <= len(item.profile) <= MAX_EXACT_PROFILE:
            raise ValueError("outside asset capacity")
        items.append({"kind": item.kind, "stem": item.stem, "caption": item.caption,
                      "publishedAt": item.published_at, "pngSha256": item.png_sha256,
                      "profileSha256": item.profile_sha256,
                      "pngBase64": b64encode(item.png).decode("ascii"),
                      "profileBase64": b64encode(item.profile).decode("ascii")})
    return {"schema": 1, "proof": proof, "items": items}


def _make_catalog(db_factory, jwks, *, enabled, cutoff, diagnostic=None, backend_diagnostic=None):
    def app(env, start):
        if (enabled is not True or env.get("PATH_INFO") != ROUTE
                or env.get("REQUEST_METHOD") != "POST" or env.get("QUERY_STRING", "")):
            return _reply(start, "404 Not Found", {"status": "not_found"})
        if not _verify(env.get("HTTP_AUTHORIZATION"), jwks, audience=AUDIENCE, required=CLAIMS, diagnostic=diagnostic,
                       allow_github_x5t=True):
            return _reply(start, "403 Forbidden", {"status": "forbidden"})
        try:
            if (env.get("CONTENT_LENGTH") != "2" or env.get("CONTENT_TYPE") != "application/json"
                    or env.get("HTTP_TRANSFER_ENCODING") or env.get("HTTP_CONTENT_ENCODING")
                    or env["wsgi.input"].read(2) != b"{}"):
                raise ValueError("not an empty fixed-scope request")
        except (KeyError, OSError, TypeError, ValueError):
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        phase, reason = "backend-init", "unavailable"

        def note(stage, detail=None):
            nonlocal phase, reason
            if stage is not None:
                phase = stage
            if detail is not None:
                reason = detail

        try:
            db = db_factory()
            if getattr(db, "prefix", None) != PREFIX:
                raise ValueError("unexpected catalog transport")
            snapshot = review_exact_public_top_three_snapshot(db, cutoff=cutoff(), enabled=True, note=note)
            phase = "output-proof"
            payload = _public_record(snapshot)
        except Exception:
            if backend_diagnostic is not None:
                try:
                    backend_diagnostic(phase, reason)
                except Exception:
                    pass
            return _reply(start, "503 Service Unavailable", {"status": "unavailable"})
        return _reply(start, "200 OK", payload)
    return app


def make_github_gallery_catalog(db_factory, *, enabled=False, backend_diagnostic=None):
    """Stock Gunicorn disables this route; no repository workflow/env is provisioned here."""
    def cutoff():
        return datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
    return _make_catalog(db_factory, _FixedGithubKeys() if enabled is True else None,
                         enabled=enabled, cutoff=cutoff, diagnostic=_log_catalog_denial,
                         backend_diagnostic=backend_diagnostic)
