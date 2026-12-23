"""Dormant operator-only read review of exact current missing legacy sidecars.

No runtime mount, apply entry point, data writer, plan persistence, selector output,
or publication. The caller must use the existing bounded catalog transport.
"""
import re
from time import monotonic

from firebase_gallery_catalog import Unavailable
from firebase_library_exact_top import (
    _discover_guest_scope, _guest_barrier, _regular_public_caption, public_caption_allowed,
)
from firebase_library_legacy_assets import BATCH_SIZE, _asset_from_record, _path, _witness
from firebase_library_legacy_witness import MAX_LEGACY_CURRENT, verify_legacy_public_guest
from firebase_library_source_snapshot import PREFIX, SECONDS
from firebase_library_visibility_review import _review_visible_sources
from firestore_server import FirestoreError, gallery_deadline_scope, gallery_read_deadline
from regular_gallery_github_read import _FixedGithubKeys, _reply, _verify
from regular_gallery_legacy_migration import CLAIMS as MIGRATION_CLAIMS, approved_selectors

ROUTE = "/api/expert/v2/gallery/legacy-regular-review"
AUDIENCE = "urn:pointify:render:preview:legacy-regular-review:v1"
WORKFLOW = MIGRATION_CLAIMS["workflow_ref"].replace(
    "community-legacy-regular-migration.yml", "community-legacy-regular-review.yml",
)
CLAIMS = MIGRATION_CLAIMS | {"workflow_ref": WORKFLOW}
_RUN = re.compile(r"[1-9][0-9]{0,19}")
_ATTEMPT = re.compile(r"[1-9][0-9]{0,5}")


def _review_rows(db, tx, legacy, approved, check):
    if type(legacy) is not dict or len(legacy) > MAX_LEGACY_CURRENT:
        raise Unavailable()
    items = tuple((source, _witness(witness, ident)) for ident, (source, witness) in legacy.items())
    paths = tuple(_path(item) for _, item in items)
    if len(paths) != len(set(paths)):
        raise Unavailable()
    missing, outside = [], 0
    for offset in range(0, len(paths), BATCH_SIZE):
        batch = paths[offset:offset + BATCH_SIZE]
        check()
        try:
            rows = db.read(tx, *batch, require_complete=True)
        except FirestoreError as error:
            if error.code != "READ_CAP" or len(batch) == 1:
                raise
            rows = []
            for path in batch:
                check()
                single = db.read(tx, path, require_complete=True)
                if len(single) != 1:
                    raise Unavailable()
                rows.extend(single)
        if len(rows) != len(batch):
            raise Unavailable()
        for (source, item), row in zip(items[offset:offset + BATCH_SIZE], rows, strict=True):
            check()
            if row is not None:
                _asset_from_record(item, row)  # Reject mismatch; not a missing asset.
                continue
            missing.append(_regular_public_caption(item.source_id, source))
            outside += item.source_id not in approved
    return {"schema": 1, "witnessed": len(items), "missing": len(missing),
            "outsideApproved": outside, "captions": sorted(missing)}


def _safe_result(result):
    if type(result) is not dict or set(result) != {"schema", "witnessed", "missing", "outsideApproved", "captions"}:
        raise Unavailable()
    if any(type(result[key]) is not int for key in ("schema", "witnessed", "missing", "outsideApproved")):
        raise Unavailable()
    if (result["schema"] != 1 or not 0 <= result["outsideApproved"] <= result["missing"] <= result["witnessed"] <= MAX_LEGACY_CURRENT
            or type(result["captions"]) is not list or len(result["captions"]) != result["missing"]
            or any(not public_caption_allowed("vector", value) for value in result["captions"])):
        raise Unavailable()
    return result


def review_missing(db_factory, approved, *, guest_read=None):
    """Same bounded current proof; counts leave only after independent guest recheck."""
    deadline = gallery_read_deadline()
    if deadline is None or not callable(db_factory):
        raise Unavailable()

    def check():
        if monotonic() >= deadline:
            raise Unavailable()

    def scoped():
        check()
        db = db_factory()
        cutoff = getattr(db, "read_deadline", None)
        if (getattr(db, "prefix", None) != PREFIX or getattr(db, "catalog_snapshot", False) is not True
                or type(cutoff) not in (float, int) or cutoff > deadline - (SECONDS - 40)):
            raise Unavailable()
        return db

    discovery = scoped()
    regular, _ = _discover_guest_scope(discovery, check, include_regular=True)
    before, _ = _guest_barrier(regular, (), guest_read, None, check, deadline=deadline)
    db = scoped()
    if discovery is db:
        raise Unavailable()

    def read(tx):
        legacy = {}
        _review_visible_sources(db, tx, check, legacy_witnesses=legacy, guest_read=before.get,
                                legacy_expert_full=True, bracketed=True)
        result = _review_rows(db, tx, legacy, approved, check)
        return (result, tuple(legacy.values())), []

    result, legacy = db.transact(read, read_only=True)
    check()
    after, _ = _guest_barrier(tuple(witness.source_id for _, witness in legacy), (), guest_read, None,
                              check, deadline=deadline)
    for source, witness in legacy:
        check()
        if verify_legacy_public_guest(source, guest_read=after.get) != witness:
            raise Unavailable()
    check()
    return _safe_result(result)


def make_review(db_factory, raw, *, enabled=False, jwks=None, review=review_missing):
    """Route factory only; deliberately not mounted. No body, query, selector or apply."""
    approved = approved_selectors(raw)
    ready = enabled is True and approved is not None
    keys = (jwks if jwks is not None else _FixedGithubKeys()) if ready else None

    def app(env, start):
        if not ready or env.get("PATH_INFO") != ROUTE:
            return _reply(start, "404 Not Found", {"status": "not_found"})
        run, attempt = env.get("HTTP_X_POINTIFY_RUN_ID"), env.get("HTTP_X_POINTIFY_RUN_ATTEMPT")
        if (type(run) is not str or _RUN.fullmatch(run) is None
                or type(attempt) is not str or _ATTEMPT.fullmatch(attempt) is None
                or not _verify(env.get("HTTP_AUTHORIZATION"), keys, audience=AUDIENCE,
                               required=CLAIMS | {"run_id": run, "run_attempt": attempt}, allow_github_x5t=True)):
            return _reply(start, "403 Forbidden", {"status": "forbidden"})
        if (env.get("REQUEST_METHOD") != "GET" or env.get("QUERY_STRING", "") or env.get("CONTENT_LENGTH", "") not in ("", "0")
                or env.get("HTTP_TRANSFER_ENCODING") or env.get("HTTP_CONTENT_ENCODING") or env.get("CONTENT_TYPE")):
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        try:
            with gallery_deadline_scope(monotonic() + SECONDS):
                result = _safe_result(review(db_factory, approved))
                if monotonic() >= gallery_read_deadline():
                    raise Unavailable()
        except Exception:
            return _reply(start, "503 Service Unavailable", {"status": "unavailable"})
        return _reply(start, "200 OK", result)

    return app
