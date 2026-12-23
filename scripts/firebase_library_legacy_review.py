"""Dormant operator-only read review of exact current missing legacy sidecars.

No runtime mount, durable plan storage, selector output or publication. The caller
must use the existing bounded catalog transport. Repair contract remains dormant.
"""
from dataclasses import dataclass
from hashlib import sha256
import json
import re
from secrets import token_hex
from threading import Lock
from time import monotonic

from firebase_gallery_catalog import Unavailable
from firebase_library_exact_top import (
    _discover_guest_scope, _guest_barrier, _regular_public_caption, public_caption_allowed,
)
from firebase_library_legacy_assets import (
    BATCH_SIZE, _MAX_TOTAL_BYTES, _asset_from_record, _path, _record, _render_record, _witness,
)
from firebase_library_legacy_witness import (
    MAX_LEGACY_CURRENT, read_legacy_public_regular_witness, verify_legacy_public_guest,
)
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


def _review_rows(db, tx, legacy, approved, check, *, _missing=None):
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
            if _missing is not None:
                _missing.append(item)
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


def _review_missing(db_factory, approved, *, guest_read=None):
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
        missing = []
        result = _review_rows(db, tx, legacy, approved, check, _missing=missing)
        return (result, tuple(legacy.values()), tuple(missing)), []

    result, legacy, missing = db.transact(read, read_only=True)
    check()
    after, _ = _guest_barrier(tuple(witness.source_id for _, witness in legacy), (), guest_read, None,
                              check, deadline=deadline)
    for source, witness in legacy:
        check()
        if verify_legacy_public_guest(source, guest_read=after.get) != witness:
            raise Unavailable()
    check()
    return _safe_result(result), missing


def review_missing(db_factory, approved, *, guest_read=None):
    result, _ = _review_missing(db_factory, approved, guest_read=guest_read)
    return result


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

# Not mounted or dispatched. A separate protected environment is required for apply.
APPLY_ENVIRONMENT = "pointify-preview-legacy-regular-repair"
APPLY_AUDIENCE = "urn:pointify:render:preview:legacy-regular-repair:v1"
APPLY_CLAIMS = CLAIMS | {
    "environment": APPLY_ENVIRONMENT,
    "sub": CLAIMS["sub"].rsplit(":", 1)[0] + ":" + APPLY_ENVIRONMENT,
}
_PLAN_SECONDS = 300
_USED_SECONDS = 900
_MAX_USED = 8
_REPAIR_PURPOSE = "pointify-preview-legacy-regular-create-only:v1"


def _signed_run(env, keys, *, apply=False, workflow_sha=None):
    run, attempt = env.get("HTTP_X_POINTIFY_RUN_ID"), env.get("HTTP_X_POINTIFY_RUN_ATTEMPT")
    pinned = {} if workflow_sha is None else {"workflow_sha": workflow_sha, "sha": workflow_sha, "event_name": "workflow_dispatch"}
    if (type(run) is not str or _RUN.fullmatch(run) is None
            or type(attempt) is not str or _ATTEMPT.fullmatch(attempt) is None
            or (workflow_sha is not None and attempt != "1")
            or not _verify(env.get("HTTP_AUTHORIZATION"), keys, audience=APPLY_AUDIENCE if apply else AUDIENCE,
                           required=(APPLY_CLAIMS if apply else CLAIMS) | pinned | {"run_id": run, "run_attempt": attempt},
                           allow_github_x5t=True)):
        raise Unavailable()
    return (CLAIMS["repository_id"], CLAIMS["actor_id"], WORKFLOW, run, attempt)


@dataclass(frozen=True, repr=False)
class _ExactRevision:
    source_id: str
    created: str
    version: str
    published: str | None
    digest: str


def _exact_revisions(missing):
    if type(missing) is not tuple or not 1 <= len(missing) <= MAX_LEGACY_CURRENT:
        raise Unavailable()
    values = []
    for item in missing:
        current = _witness(item, item.source_id)
        values.append(_ExactRevision(current.source_id, current.source_create_time, current.source_version,
                                     current.published_at, current.profile_sha256))
    if len({item.source_id for item in values}) != len(values):
        raise Unavailable()
    return tuple(sorted(values, key=lambda item: item.source_id))


@dataclass(frozen=True, repr=False)
class _PrivatePlan:
    identity: tuple
    revisions: tuple
    approved: tuple
    nonce: str
    expires: float
    summary: tuple


@dataclass(frozen=True, repr=False)
class VerifiedRepairAuthorization:
    """Claims returned only by a trusted, independent operator-approval verifier.

    Never deserialize these claims directly from the requesting job. The future
    issuer must present exact witnessed identities/revisions privately for explicit
    approval, not infer consent from nonunique public captions or old migration scope.
    Its signature, purpose and validity must be independently verified.
    """
    purpose: str
    identity: tuple
    nonce: str
    revisions: tuple


class DormantLegacyRepair:
    """One process-local plan; restart or another worker cannot apply it.

    No durable storage, external selector, token, or payload retained; consumed
    attempts are temporarily retained within this worker, not a durable replay
    guarantee. A fresh random nonce invalidates approval after restart/reprepare.
    Requires independently verified exact operator authorization and a separately
    protected same-run apply identity; not wired to any endpoint. Expiry checks
    gate admission and precommit only, not network commit completion.
    """
    def __init__(self, *, clock=monotonic, verify_authorization=None):
        self._clock = clock
        self._verify_authorization = verify_authorization
        self._lock = Lock()
        self._plan = None
        self._used = {}

    def _prune(self):
        now = self._clock()
        self._used = {identity: deadline for identity, deadline in self._used.items() if deadline > now}
        if self._plan is not None and self._plan.expires <= now:
            self._plan = None

    def _current_review(self, db_factory, approved):
        if type(approved) is not tuple or len(approved) != BATCH_SIZE:
            raise Unavailable()
        from regular_firestore_contract import DESIGN
        if any(type(item) is not str or DESIGN.fullmatch(item) is None for item in approved) or len(set(approved)) != BATCH_SIZE:
            raise Unavailable()
        with gallery_deadline_scope(monotonic() + SECONDS):
            result, missing = _review_missing(db_factory, approved)
            if monotonic() >= gallery_read_deadline():
                raise Unavailable()
        return result, missing

    def _identity(self, env, keys, *, apply=False):
        return _signed_run(env, keys, apply=apply)

    def _receipt(self, plan, result):
        return result

    def _authorize(self, authorization, keys, plan, identity):
        if authorization is None or not callable(self._verify_authorization):
            raise Unavailable()
        try:
            claims = self._verify_authorization(authorization)
        except Exception:
            raise Unavailable() from None
        expected = VerifiedRepairAuthorization(_REPAIR_PURPOSE, plan.identity, plan.nonce, plan.revisions)
        if type(claims) is not VerifiedRepairAuthorization or claims != expected:
            raise Unavailable()

    def _matches_identity(self, plan, identity):
        return plan.identity == identity

    def prepare(self, env, keys, db_factory, approved):
        identity = self._identity(env, keys)
        result, missing = self._current_review(db_factory, approved)
        result = _safe_result(result)
        revisions = _exact_revisions(missing)
        if result["missing"] != len(revisions) or len(revisions) > BATCH_SIZE:
            raise Unavailable()
        with self._lock:
            self._prune()
            if self._plan is not None or identity in self._used or len(self._used) >= _MAX_USED:
                raise Unavailable()
            now = self._clock()
            plan = _PrivatePlan(identity, revisions, approved, token_hex(32), now + _PLAN_SECONDS, _summary(result))
            receipt = self._receipt(plan, result)
            self._plan = plan
            self._used[identity] = now + _USED_SECONDS
        return receipt

    def apply(self, env, keys, db_factory, approved, writer_factory, native_pin, *,
              authorization=None, read_witness=read_legacy_public_regular_witness, render_png=None):
        identity = self._identity(env, keys, apply=True)
        with self._lock:
            self._prune()
            plan = self._plan
            if plan is None or not self._matches_identity(plan, identity):
                raise Unavailable()
            self._plan = None  # Consume before any read/render/write; never retry implicitly.

        def check():
            if self._clock() >= plan.expires:
                raise Unavailable()

        check()
        if approved != plan.approved:
            raise Unavailable()
        # The old approved batch is read-only classification context, never a grant
        # for newly discovered selectors.
        self._authorize(authorization, keys, plan, identity)
        check()
        result, missing = self._current_review(db_factory, approved)
        if _summary(_safe_result(result)) != plan.summary or _exact_revisions(missing) != plan.revisions:
            raise Unavailable()
        check()
        if render_png is None:
            from regular_publication_mount import staged_renderer
            render_png = staged_renderer(native_pin)
        if not callable(render_png):
            raise Unavailable()
        by_source = {item.source_id: item for item in missing}
        exact = tuple(by_source[key.source_id] for key in plan.revisions)
        rows = tuple(_record(item, render_png(_render_record(item.profile), trusted_revision=_path(item)[1])) for item in exact)
        if sum(len(row["png"]) + len(row["profile"]) for row in rows) > _MAX_TOTAL_BYTES:
            raise Unavailable()
        check()
        db = writer_factory()
        if (getattr(db, "prefix", None) != PREFIX or getattr(db, "catalog_snapshot", True) is not False
                or getattr(db, "read_deadline", None) is not None):
            raise Unavailable()

        def create(tx):
            check()
            # Independent live guest witness and all owner/erasure/visibility gates
            # are revalidated for every exact source in the atomic write transaction.
            fresh = tuple(_witness(read_witness(db, tx, item.source_id), item.source_id) for item in exact)
            if fresh != exact or _exact_revisions(fresh) != plan.revisions:
                raise Unavailable()
            paths = tuple(_path(item) for item in fresh)
            old = db.read(tx, *paths, require_complete=True)
            if len(old) != len(paths) or any(item is not None for item in old):
                raise Unavailable()  # Never overwrite or accept a mixed/raced batch.
            check()
            return len(paths), [db.write(path, row, exists=False) for path, row in zip(paths, rows, strict=True)]

        return db.transact(create)

def _summary(result):
    return (result["witnessed"], result["missing"], result["outsideApproved"], tuple(result["captions"]))


def _commitment(plan, workflow_sha):
    # The secret random salt never leaves process memory. The returned digest is
    # non-bearer correlation metadata; it reveals no selector, bytes or revision.
    payload = [_REPAIR_PURPOSE, workflow_sha, plan.identity, plan.nonce, plan.summary,
               [(item.source_id, item.created, item.version, item.published, item.digest) for item in plan.revisions]]
    return sha256(json.dumps(payload, ensure_ascii=True, separators=(",", ":")).encode("ascii")).hexdigest()


class PinnedGithubLegacyRepair(DormantLegacyRepair):
    """Dormant concrete signer/verifier for a separately reviewed workflow.

    The reviewed, pinned workflow must emit only the safe receipt and pass its
    exact commitment unchanged to a separate protected owner-approved apply job.
    GitHub OIDC must sign the audience containing that commitment. A user who can
    request an arbitrary audience after a bypassed/misconfigured gate is not a
    reviewer; activation therefore requires actual independently verified gate
    configuration and a workflow containing no interactive scope substitution.
    This class does not provision the gate, workflow, service mount or credentials.
    """
    def __init__(self, workflow_sha, *, enabled=False, clock=monotonic):
        super().__init__(clock=clock)
        self._workflow_sha = workflow_sha
        self._ready = (enabled is True and type(workflow_sha) is str
                       and re.fullmatch(r"[0-9a-f]{40}", workflow_sha) is not None
                       and workflow_sha != "0" * 40)

    def _identity(self, env, keys, *, apply=False):
        if not self._ready:
            raise Unavailable()
        return _signed_run(env, keys, apply=apply, workflow_sha=self._workflow_sha)

    def _receipt(self, plan, result):
        return result | {"purpose": _REPAIR_PURPOSE, "commitment": _commitment(plan, self._workflow_sha),
                         "expiresInSeconds": _PLAN_SECONDS}

    def _authorize(self, authorization, keys, plan, identity):
        if not self._ready or type(authorization) is not str:
            raise Unavailable()
        run, attempt = plan.identity[-2:]
        required = APPLY_CLAIMS | {"workflow_sha": self._workflow_sha, "sha": self._workflow_sha,
                                   "event_name": "workflow_dispatch", "run_id": run, "run_attempt": attempt}
        audience = APPLY_AUDIENCE + ":commitment:" + _commitment(plan, self._workflow_sha)
        # Verify an independently signed scoped OIDC bearer from the approved
        # same-run apply job. The client-provided digest is never used to select rows.
        if not _verify(authorization, keys, audience=audience, required=required, allow_github_x5t=True):
            raise Unavailable()

MANUAL_APPLY_ROUTE = "/api/expert/v2/gallery/legacy-regular-repair"
MANUAL_APPLY_AUDIENCE = "urn:pointify:render:preview:legacy-regular-owner-repair:v1"
MANUAL_APPLY_WORKFLOW = WORKFLOW.replace("community-legacy-regular-review.yml", "community-legacy-regular-repair.yml")
MANUAL_APPLY_CLAIMS = CLAIMS | {"workflow_ref": MANUAL_APPLY_WORKFLOW}


class ManualOwnerLegacyRepair(PinnedGithubLegacyRepair):
    """Second explicit owner-authorized dispatch, not independent reviewer proof."""
    def _identity(self, env, keys, *, apply=False):
        if not apply:
            return super()._identity(env, keys, apply=False)
        run, attempt = env.get("HTTP_X_POINTIFY_RUN_ID"), env.get("HTTP_X_POINTIFY_RUN_ATTEMPT")
        if (not self._ready or type(run) is not str or _RUN.fullmatch(run) is None or attempt != "1"
                or not _verify(env.get("HTTP_AUTHORIZATION"), keys, audience=MANUAL_APPLY_AUDIENCE,
                               required=self._manual_claims(run), allow_github_x5t=True)):
            raise Unavailable()
        return (CLAIMS["repository_id"], CLAIMS["actor_id"], MANUAL_APPLY_WORKFLOW, run, attempt)

    def _manual_claims(self, run):
        return MANUAL_APPLY_CLAIMS | {"workflow_sha": self._workflow_sha, "sha": self._workflow_sha,
                                     "event_name": "workflow_dispatch", "run_id": run, "run_attempt": "1"}

    def _matches_identity(self, plan, identity):
        return (plan.identity[:2] == identity[:2] and plan.identity[2] == WORKFLOW
                and identity[2] == MANUAL_APPLY_WORKFLOW and plan.identity[3] != identity[3]
                and plan.identity[4] == identity[4] == "1")

    def _authorize(self, authorization, keys, plan, identity):
        if not self._ready or type(authorization) is not str:
            raise Unavailable()
        audience = MANUAL_APPLY_AUDIENCE + ":commitment:" + _commitment(plan, self._workflow_sha)
        if not _verify(authorization, keys, audience=audience, required=self._manual_claims(identity[3]),
                       allow_github_x5t=True):
            raise Unavailable()


def make_manual_owner_repair(db_factory, writer_factory, raw, native_pin, workflow_sha, *,
                             enabled=False, jwks=None, lane=None):
    """Default-off exact route pair; no user-supplied selectors or bodies.

    The second manual workflow dispatch represents explicit owner authorization
    of the entire safe reviewed receipt. No automatic apply, reviewer assertion,
    retry, private payload/identifier output or arbitrary audience is supported.
    """
    approved = approved_selectors(raw) if enabled is True else None
    ready = (enabled is True and approved is not None and type(native_pin) is str
             and re.fullmatch(r"[0-9a-f]{64}", native_pin) is not None
             and type(workflow_sha) is str and re.fullmatch(r"[0-9a-f]{40}", workflow_sha) is not None
             and workflow_sha != "0" * 40 and callable(db_factory) and callable(writer_factory))
    if ready:
        repair = lane if lane is not None else ManualOwnerLegacyRepair(workflow_sha, enabled=True)
        keys = jwks if jwks is not None else _FixedGithubKeys()
    else:
        repair = keys = None

    def app(env, start):
        path = env.get("PATH_INFO")
        if not ready or path not in (ROUTE, MANUAL_APPLY_ROUTE):
            return _reply(start, "404 Not Found", {"status": "not_found"})
        approval = env.get("HTTP_X_POINTIFY_REPAIR_AUTHORIZATION")
        try:
            if (env.get("REQUEST_METHOD") != "POST" or env.get("CONTENT_TYPE") != "application/json"
                    or env.get("CONTENT_LENGTH") != "2" or env.get("QUERY_STRING", "")
                    or env.get("HTTP_TRANSFER_ENCODING") or env.get("HTTP_CONTENT_ENCODING")
                    or (path == ROUTE and approval is not None)
                    or (path == MANUAL_APPLY_ROUTE and type(approval) is not str)
                    or env["wsgi.input"].read(2) != b"{}"):
                raise ValueError("invalid")
        except Exception:
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        try:
            if path == ROUTE:
                result = repair.prepare(env, keys, db_factory, approved)
            else:
                count = repair.apply(env, keys, db_factory, approved, writer_factory, native_pin,
                                     authorization=approval)
                if type(count) is not int or not 1 <= count <= BATCH_SIZE:
                    raise Unavailable()
                result = {"schema": 1, "created": count}
        except Exception:
            return _reply(start, "503 Service Unavailable", {"status": "unavailable"})
        return _reply(start, "200 OK", result)

    return app
