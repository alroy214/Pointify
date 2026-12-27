"""Repository-bound, read-only full-library metadata and single-asset transport."""
from datetime import datetime, timezone
from hashlib import sha256
import json
import re
from time import monotonic

from firebase_library_exact_top import MAX_FILE_BYTES, MAX_LIBRARY_BYTES, WHOLE_LIBRARY_SECONDS
from firebase_library_source_snapshot import PREFIX
from firestore_server import gallery_deadline_scope, gallery_read_deadline
from public_cursor_library_manifest_wsgi import (
    _manifest, _respond, _unavailable, library_stage_error, make_library_manifest_wsgi,
)
from regular_gallery_github_read import REF, REPOSITORY, REPOSITORY_ID, _FixedGithubKeys, _REQUIRED, _reply, _verify
from stage_public_cursor_library import ASSET, DIGEST, MAX_MANIFEST_BYTES

MANIFEST_ROUTE = "/api/expert/v2/gallery/library-manifest"
ASSET_ROUTE = "/api/expert/v2/gallery/library-asset"
CATALOG_ROUTE = "/api/expert/v2/gallery/library-catalog"
BUNDLE_ROUTE = "/api/expert/v2/gallery/library-bundle"
BUNDLE_MAGIC = b"POINTIFY-LIBRARY/1\n"
BUNDLE_MAX = len(BUNDLE_MAGIC) + 8 + 2 * MAX_MANIFEST_BYTES + MAX_LIBRARY_BYTES
AUDIENCE = "urn:pointify:render:preview:gallery-library:v1"
ENVIRONMENT = "pointify-preview-cursor-library-readonly"
WORKFLOW = REPOSITORY + "/.github/workflows/community-cursor-library.yml@" + REF
OWNER_ID = "31711733"
_owner, _repo = REPOSITORY.split("/", 1)
CLAIMS = _REQUIRED | {
    "workflow_ref": WORKFLOW, "environment": ENVIRONMENT, "repository_owner_id": OWNER_ID,
    "sub": f"repo:{_owner}@{OWNER_ID}/{_repo}@{REPOSITORY_ID}:environment:{ENVIRONMENT}",
}
WRITER_AUDIENCE = "urn:pointify:render:preview:gallery-library-writer:v1"
WRITER_ENVIRONMENT = "pointify-preview-cursor-library-writer"
WRITER_WORKFLOW = REPOSITORY + "/.github/workflows/community-cursor-library-publish.yml@" + REF
WRITER_CLAIMS = CLAIMS | {
    "workflow_ref": WRITER_WORKFLOW, "environment": WRITER_ENVIRONMENT, "actor_id": OWNER_ID,
    "sub": f"repo:{_owner}@{OWNER_ID}/{_repo}@{REPOSITORY_ID}:environment:{WRITER_ENVIRONMENT}",
}
REQUEST_MAX = 384
EVENT_WRITER_AUDIENCE = "urn:pointify:render:preview:gallery-library-event-writer:v1"
EVENT_WRITER_ENVIRONMENT = "pointify-preview-cursor-library-event-writer"
EVENT_WRITER_WORKFLOW = REPOSITORY + "/.github/workflows/community-cursor-library-event.yml@" + REF
_EVENT_BOT_ACTOR_ID = re.compile(r"[1-9][0-9]{0,18}")


def verify_library_event_writer(raw, jwks, *, trusted_app_actor_id=None):
    """Unwired verifier; the expected App actor ID must come from trusted config, never a wake."""
    if (type(trusted_app_actor_id) is not str or not _EVENT_BOT_ACTOR_ID.fullmatch(trusted_app_actor_id)
            or trusted_app_actor_id == OWNER_ID):
        return False
    required = CLAIMS | {
        "workflow_ref": EVENT_WRITER_WORKFLOW,
        "job_workflow_ref": EVENT_WRITER_WORKFLOW,
        "environment": EVENT_WRITER_ENVIRONMENT,
        "actor_id": trusted_app_actor_id,
        "sub": f"repo:{_owner}@{OWNER_ID}/{_repo}@{REPOSITORY_ID}:environment:{EVENT_WRITER_ENVIRONMENT}",
    }
    return _verify(raw, jwks, audience=EVENT_WRITER_AUDIENCE, required=required, allow_github_x5t=True)


def _owner_attribution_claims(source, run):
    # Only trusted server configuration can select the one reviewed refresh run.
    # GitHub does not sign workflow_dispatch input values: enrollment also
    # requires reviewing that exact workflow and its actual refresh-public run.
    if (type(source) is not str or re.fullmatch(r"[a-f0-9]{40}", source) is None
            or type(run) is not str or _EVENT_BOT_ACTOR_ID.fullmatch(run) is None):
        return None
    return WRITER_CLAIMS | {
        "actor": "alroy214", "sha": source, "job_workflow_ref": WRITER_WORKFLOW,
        "job_workflow_sha": source, "run_id": run, "run_attempt": "1",
    }


def _selector_request(environ, *, catalog):
    limits = {"revision": DIGEST} if catalog else {"revision": DIGEST, "file": ASSET, "sha256": DIGEST}

    def pairs(items):
        if len(items) != len(limits) or {key for key, _ in items} != limits.keys():
            raise ValueError("invalid selector")
        return dict(items)

    raw = environ.get("CONTENT_LENGTH")
    if (environ.get("REQUEST_METHOD") != "POST" or environ.get("QUERY_STRING", "")
            or environ.get("CONTENT_TYPE") != "application/json"
            or environ.get("HTTP_TRANSFER_ENCODING") or environ.get("HTTP_CONTENT_ENCODING")
            or type(raw) is not str or not raw.isascii() or not raw.isdecimal()
            or len(raw) > 3 or not 1 <= int(raw) <= REQUEST_MAX):
        raise ValueError("invalid request")
    payload = environ["wsgi.input"].read(int(raw))
    if type(payload) is not bytes or len(payload) != int(raw):
        raise ValueError("invalid request")
    data = json.loads(payload.decode("ascii"), object_pairs_hook=pairs)
    if (type(data) is not dict or data.keys() != limits.keys()
            or any(type(data[key]) is not str or pattern.fullmatch(data[key]) is None
                   for key, pattern in limits.items())):
        raise ValueError("invalid selector")
    return data


def _catalog_bytes(staged, revision):
    catalog = staged.catalog(revision=revision)
    body = json.dumps({"schema": 1, "revision": revision, **catalog},
                      sort_keys=True, separators=(",", ":")).encode("ascii")
    if not 1 <= len(body) <= MAX_MANIFEST_BYTES:
        raise ValueError("unavailable")
    return body


def _exact_asset(staged, item):
    asset = staged.asset(item["file"], sha256_digest=item["sha256"])
    if (type(asset) is not bytes or not 1 <= len(asset) <= MAX_FILE_BYTES
            or len(asset) != item["bytes"] or sha256(asset).hexdigest() != item["sha256"]):
        raise ValueError("unavailable")
    return asset


def _bundle(staged):
    """Validate all claims and exact bytes before handing a body to the WSGI server."""
    manifest_bytes = _manifest(staged)
    proof = json.loads(manifest_bytes)
    catalog_bytes = _catalog_bytes(staged, proof["revision"])
    parts = [BUNDLE_MAGIC, len(manifest_bytes).to_bytes(4, "big"), manifest_bytes,
             len(catalog_bytes).to_bytes(4, "big"), catalog_bytes]
    payload_bytes = 0
    # _manifest has already verified sorted unique filenames and complete pairs.
    for item in proof["assets"]:
        payload_bytes += item["bytes"]
        if payload_bytes > MAX_LIBRARY_BYTES:
            raise ValueError("unavailable")
        parts.append(_exact_asset(staged, item))
    size = sum(map(len, parts))
    if size > BUNDLE_MAX:
        raise ValueError("unavailable")
    # Lists reuse immutable asset objects; no second 64 MB body allocation.
    return size, parts


def _binary(start, size, parts):
    start("200 OK", [("Content-Type", "application/octet-stream"), ("Content-Length", str(size)),
                     ("Cache-Control", "no-store"), ("X-Content-Type-Options", "nosniff")])
    return parts


def _bundle_request(environ):
    return (environ.get("REQUEST_METHOD") == "GET" and environ.get("QUERY_STRING", "") == ""
            and environ.get("CONTENT_LENGTH", "") in ("", "0") and not environ.get("HTTP_TRANSFER_ENCODING")
            and not environ.get("HTTP_CONTENT_ENCODING"))


def _make_library(read_complete_stage, jwks, *, enabled, backend_diagnostic=None, writer_enabled=False,
                  event_writer_actor_id=None, owner_attribution_source=None, owner_attribution_run=None,
                  read_attribution_stage=None):
    v2_claims = (_owner_attribution_claims(owner_attribution_source, owner_attribution_run)
                 if writer_enabled is True and callable(read_attribution_stage) else None)

    def authorize(env):
        auth = env.get("HTTP_AUTHORIZATION")
        # The writer job can read the complete bundle and independently refresh
        # its manifest. It gains neither this service's item routes nor any write.
        if (writer_enabled is True and env.get("REQUEST_METHOD") == "GET"
                and env.get("PATH_INFO") in (MANIFEST_ROUTE, BUNDLE_ROUTE)
                and _verify(auth, jwks, audience=WRITER_AUDIENCE, required=WRITER_CLAIMS, allow_github_x5t=True)):
            return True
        if (event_writer_actor_id is not None and env.get("REQUEST_METHOD") == "GET"
                and env.get("PATH_INFO") in (MANIFEST_ROUTE, BUNDLE_ROUTE)
                and verify_library_event_writer(auth, jwks, trusted_app_actor_id=event_writer_actor_id)):
            return True
        return _verify(auth, jwks, audience=AUDIENCE, required=CLAIMS, allow_github_x5t=True)

    def dispatch(env, start):
        path = env.get("PATH_INFO")
        if enabled is not True or path not in (MANIFEST_ROUTE, ASSET_ROUTE, CATALOG_ROUTE, BUNDLE_ROUTE):
            return _reply(start, "404 Not Found", {"status": "not_found"})
        phase, reason = "backend-init", "unavailable"

        def note(stage, detail=None):
            nonlocal phase, reason
            if stage is not None:
                phase = stage
            if detail is not None:
                reason = detail

        def load():
            if backend_diagnostic is None:
                return read_complete_stage()
            staged = read_complete_stage(note=note)
            note("output-proof")
            return staged

        def failed_stage():
            if backend_diagnostic is not None:
                try:
                    backend_diagnostic(phase, reason)
                except Exception:
                    pass

        # Preserve the previous item-route scope: the protected owner gets a
        # complete v2 bundle with its embedded catalog, never a new selector.
        if (v2_claims is not None and path in (MANIFEST_ROUTE, BUNDLE_ROUTE)
                and env.get("REQUEST_METHOD") == "GET"
                and _verify(env.get("HTTP_AUTHORIZATION"), jwks, audience=WRITER_AUDIENCE,
                            required=v2_claims, allow_github_x5t=True)):
            if not _bundle_request(env):
                return _reply(start, "400 Bad Request", {"status": "invalid_request"})
            try:
                from stage_expert_attribution_v2 import _StagedExpertAttributionV2
                staged = read_attribution_stage(note=note)
                note("output-proof")
                if type(staged) is not _StagedExpertAttributionV2:
                    raise ValueError("unavailable")
                _manifest(staged.base)  # Retain all strict v1 pair/asset bounds.
                if path == MANIFEST_ROUTE:
                    result = staged.manifest_bytes()
                else:
                    size, parts = staged.bundle()
                    if not 0 < size <= BUNDLE_MAX:
                        raise ValueError("unavailable")
                if monotonic() >= gallery_read_deadline():
                    note(None, "library-wall-deadline")
                    raise ValueError("unavailable")
            except Exception as error:
                failed_stage()
                return _unavailable(start, library_stage_error(error))
            if path == MANIFEST_ROUTE:
                return _respond(start, "200 OK", result)
            return _binary(start, size, parts)
        if path == MANIFEST_ROUTE:
            if env.get("HTTP_CONTENT_ENCODING"):
                return _reply(start, "400 Bad Request", {"status": "invalid_request"})
            manifest = make_library_manifest_wsgi(
                path=MANIFEST_ROUTE, authorize=authorize, read_complete_stage=load, on_failed_stage=failed_stage,
            )
            return manifest(env, start)
        if not authorize(env):
            return _reply(start, "403 Forbidden", {"status": "forbidden"})
        if path == BUNDLE_ROUTE:
            if not _bundle_request(env):
                return _reply(start, "400 Bad Request", {"status": "invalid_request"})
            try:
                size, parts = _bundle(load())
                if monotonic() >= gallery_read_deadline():
                    note(None, "library-wall-deadline")
                    raise ValueError("unavailable")
            except Exception as error:
                failed_stage()
                return _unavailable(start, library_stage_error(error))
            return _binary(start, size, parts)
        try:
            selector = _selector_request(env, catalog=path == CATALOG_ROUTE)
        except Exception:
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        try:
            staged = load()
            proof = json.loads(_manifest(staged))
            if path == CATALOG_ROUTE:
                if proof["revision"] != selector["revision"]:
                    raise ValueError("unavailable")
                return _respond(start, "200 OK", _catalog_bytes(staged, selector["revision"]))
            matches = [item for item in proof["assets"] if item["file"] == selector["file"]]
            if (proof["revision"] != selector["revision"] or len(matches) != 1
                    or matches[0]["sha256"] != selector["sha256"]):
                raise ValueError("unavailable")
            asset = _exact_asset(staged, matches[0])
        except Exception:
            failed_stage()
            return _reply(start, "503 Service Unavailable", {"status": "unavailable"})
        return _binary(start, len(asset), [asset])

    def app(env, start):
        # One absolute read budget for discovery, both guest barriers and the
        # authoritative snapshot. A fresh transport cannot reset this budget.
        with gallery_deadline_scope(monotonic() + WHOLE_LIBRARY_SECONDS):
            return dispatch(env, start)

    return app


def make_github_gallery_library(db_factory, *, enabled=False, backend_diagnostic=None, read_legacy_assets=None,
                                 writer_enabled=False, expert_guest_read=None, read_legacy_asset_batch=None,
                                 discovery_factory=None, event_writer_actor_id=None,
                                 owner_attribution_source=None, owner_attribution_run=None,
                                 owner_attribution_factory=None):
    from stage_public_cursor_library import stage_cursor_library

    def stage(*, note=lambda *_: None):
        db = db_factory()
        if getattr(db, "prefix", None) != PREFIX:
            raise ValueError("unexpected library transport")
        cutoff = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
        return stage_cursor_library(
            db, cutoff=cutoff, enabled=True, note=note, read_legacy_assets=read_legacy_assets,
            expert_guest_read=expert_guest_read, read_legacy_asset_batch=read_legacy_asset_batch,
            discovery_factory=discovery_factory,
        )

    attribution_stage = None
    if callable(owner_attribution_factory) and _owner_attribution_claims(owner_attribution_source, owner_attribution_run):
        def attribution_stage(*, note=lambda *_: None):
            from stage_expert_attribution_v2 import stage_expert_attribution_v2
            db = owner_attribution_factory()
            if getattr(db, "prefix", None) != PREFIX:
                raise ValueError("unexpected library transport")
            cutoff = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
            return stage_expert_attribution_v2(
                db, cutoff=cutoff, enabled=True, clock=monotonic, note=note,
                read_legacy_assets=read_legacy_assets, expert_guest_read=expert_guest_read,
                read_legacy_asset_batch=read_legacy_asset_batch, discovery_factory=discovery_factory,
            )

    return _make_library(stage, _FixedGithubKeys() if enabled is True else None, enabled=enabled,
                         backend_diagnostic=backend_diagnostic, writer_enabled=writer_enabled,
                         event_writer_actor_id=event_writer_actor_id,
                         owner_attribution_source=owner_attribution_source, owner_attribution_run=owner_attribution_run,
                         read_attribution_stage=attribution_stage)
