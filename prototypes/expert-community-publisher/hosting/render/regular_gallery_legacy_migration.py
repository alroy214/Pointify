"""Explicit operator-only one-off for the fixed pre-approved legacy Regular batch."""
import json

from firebase_library_legacy_assets import BATCH_SIZE, persist_reviewed_legacy_regular_batch
from regular_firestore_contract import DESIGN, PREFIX
from regular_gallery_github_read import REF, REPOSITORY, REPOSITORY_ID, _FixedGithubKeys, _REQUIRED, _reply, _verify

ROUTE = "/api/expert/v2/gallery/legacy-regular-migration"
AUDIENCE = "urn:pointify:render:preview:legacy-regular-migration:v1"
ENVIRONMENT = "pointify-preview-legacy-regular-migration"
WORKFLOW = REPOSITORY + "/.github/workflows/community-legacy-regular-migration.yml@" + REF
OWNER_ID = "31711733"
_owner, _repo = REPOSITORY.split("/", 1)
CLAIMS = _REQUIRED | {
    "workflow_ref": WORKFLOW, "environment": ENVIRONMENT, "repository_owner_id": OWNER_ID,
    "actor_id": OWNER_ID,
    "sub": f"repo:{_owner}@{OWNER_ID}/{_repo}@{REPOSITORY_ID}:environment:{ENVIRONMENT}",
}


def approved_selectors(raw):
    if type(raw) is not str or not 1 <= len(raw) <= 420:
        return None
    try:
        items = json.loads(raw)
    except (ValueError, TypeError):
        return None
    if (type(items) is not list or len(items) != BATCH_SIZE
            or any(type(item) is not str or DESIGN.fullmatch(item) is None for item in items)
            or len(set(items)) != BATCH_SIZE):
        return None
    return tuple(items)


def _make_migration(db_factory, selectors, native_pin, jwks, *, enabled,
                    migrate=persist_reviewed_legacy_regular_batch):
    def app(env, start):
        if enabled is not True or selectors is None or env.get("PATH_INFO") != ROUTE:
            return _reply(start, "404 Not Found", {"status": "not_found"})
        if not _verify(env.get("HTTP_AUTHORIZATION"), jwks, audience=AUDIENCE, required=CLAIMS,
                       allow_github_x5t=True):
            return _reply(start, "403 Forbidden", {"status": "forbidden"})
        try:
            if (env.get("REQUEST_METHOD") != "POST" or env.get("CONTENT_TYPE") != "application/json"
                    or env.get("CONTENT_LENGTH") != "2" or env.get("QUERY_STRING", "")
                    or env.get("HTTP_TRANSFER_ENCODING") or env.get("HTTP_CONTENT_ENCODING")
                    or env["wsgi.input"].read(2) != b"{}"):
                raise ValueError("invalid")
        except Exception:
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        try:
            db = db_factory()
            if db.prefix != PREFIX or db.catalog_snapshot is not False:
                raise ValueError("not a writer")
            count = migrate(db, selectors, native_pin=native_pin)
            if type(count) is not int or count not in (0, BATCH_SIZE):
                raise ValueError("invalid result")
        except Exception:
            return _reply(start, "503 Service Unavailable", {"status": "unavailable"})
        return _reply(start, "200 OK", {"schema": 1, "migrated": count})
    return app


def make_legacy_migration(db_factory, raw, native_pin, *, enabled=False):
    from regular_publication_mount import staged_renderer

    selections = approved_selectors(raw)
    ready = enabled is True and selections is not None and staged_renderer(native_pin) is not None
    return _make_migration(db_factory, selections, native_pin, _FixedGithubKeys() if ready else None,
                           enabled=ready)
