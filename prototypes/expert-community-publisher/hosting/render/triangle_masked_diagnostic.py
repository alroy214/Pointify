"""UNMOUNTED exact historical Triangle diagnostic. No dispatch, mutation or broad lookup.

Uses only existing authenticated protected owner-read claims and the exact
already-published slot. Source review/owner authorization needed before mount.
No private backup payload, IDs, candidate wire, asset bytes, secrets or errors
are emitted. A closed gate has no data or side effects.
"""
from hashlib import sha256
import json
import re
from time import monotonic, time
from threading import Lock

from creator_portfolio_enrollment import resolve_creator_enrollment, _private_owner_path
from firestore_server import gallery_deadline_scope
from regular_event_v2_adapter import _read_current
from regular_firestore_contract import PREFIX
from regular_downstream_outcome import (
    TRIANGLE_ALIAS, TRIANGLE_STEM, TRIANGLE_PNG, TRIANGLE_PROFILE,
    TRIANGLE_SOURCE, TRIANGLE_RUN_ID, COLLECTION, _current, _key, _row,
    triangle_exact_event,
)
from regular_gallery_github_library import AUDIENCE, CLAIMS, OWNER_ID
from regular_gallery_github_read import _verify
from triangle_fork_readiness import ready as _fork_ready

ROUTE = "/api/expert/v2/gallery/library-triangle-masked-diagnostic"
REQUEST = b'{"schema":1,"purpose":"triangle-existing-accepted-receipt"}'
SLOT = 3
SECOND_RUN_ID = "51938104350"
UNKNOWN = {"schema":1, "status":"unknown"}
# Only the known accepted attempt2 row is interpretable; absent or conflicting
# observations cannot erase the witnessed begun or authorize another attempt.
_ALLOWED_PHASES = frozenset(("begun", "mutation_started", "failed_final"))


def _need(ok):
    if not ok:
        raise ValueError("unknown")


def _read_snapshot(db):
    _need(getattr(db, "prefix", None) == PREFIX)

    def read(tx):
        scope = resolve_creator_enrollment(db, tx, TRIANGLE_ALIAS)
        _need(scope.alias == TRIANGLE_ALIAS and type(scope.generation) is int and scope.generation > 0
              and type(scope.uid) is str and re.fullmatch(r"[A-Za-z0-9_-]{1,128}", scope.uid) is not None)
        owner, = db.read(tx, _private_owner_path(scope.uid, scope.generation), require_complete=True)
        _need(owner is not None and owner.fields.get("alias") == TRIANGLE_ALIAS)
        ident = f"{scope.uid}_{SLOT}"
        binding_key = sha256(("pointify-regular-private-slot-v1\n"+ident).encode("ascii")).hexdigest()
        binding, = db.read(tx, ("regularGalleryStableSlots", binding_key), require_complete=True)
        _need(binding is not None and binding.fields.get("designId") == ident
              and type(binding.fields.get("authGeneration")) is int
              and binding.fields["authGeneration"] == scope.generation)
        stable = binding.fields.get("stableId")
        _need(type(stable) is str and re.fullmatch(r"[0-9a-f]{64}", stable) is not None)
        derived_stem = "cursor-" + sha256(("pointify-regular-descriptor-stem-v1\n"+stable).encode("ascii")).hexdigest()
        _need(derived_stem == TRIANGLE_STEM)
        # Existing exact current authority verifies original head, native
        # operation, source version, generation, reverse and published assets.
        # These are committed public-target artifacts, not private backup leaves.
        event = _read_current(db, tx, scope, SLOT, expected_stable=stable)
        _need(triangle_exact_event(event))
        wire = event.dispatch_inputs()["event"]
        # Existing exact outcome helper converges on same canonical wire and
        # requires accepted, current delivery with matching source/revision.
        confirmed = _current(db, tx, wire, expected_stable=stable)
        _need(confirmed == event and triangle_exact_event(confirmed))
        key = _key(wire)
        downstream, = db.read(tx, (COLLECTION, key), require_complete=True)
        _need(downstream is not None)
        row = _row(downstream.fields, key)
        _need(row["attempt"] == 2 and row["firstRunId"] == TRIANGLE_RUN_ID
              and row["firstSource"] == TRIANGLE_SOURCE and row["runId"] == SECOND_RUN_ID
              and row["source"] == TRIANGLE_SOURCE and row.get("triangleNextSource") == TRIANGLE_SOURCE
              and row["phase"] in _ALLOWED_PHASES)
        # Equality pertains to existing source receipt vs reviewed public pins,
        # not a claim that the artifacts have reached GitHub.
        return {"schema":1, "status":"verified", "delivery":"accepted",
                "attempt":2, "phase":row["phase"], "reviewedPublicPairMatches":True}, []

    # Firestore.transact() may reopen ABORTED read-only transactions. This
    # exact diagnostic instead uses the same scoped request transport, once:
    # a single read-only begin, same transaction for every batchGet, and
    # exactly one rollback attempt (even on failure). No retries or commit.
    opened = db.request("POST", ":beginTransaction", {"options":{"readOnly":{}}})
    _need(type(opened) is dict and type(opened.get("transaction")) is str
          and 0 < len(opened["transaction"]) <= 4096 and opened["transaction"].isascii())
    tx = opened["transaction"]
    try:
        result, writes = read(tx)
        _need(writes == [])
    finally:
        # If transaction close is not confirmed, no result escapes.
        closed = db.request("POST", ":rollback", {"transaction":tx})
        _need(type(closed) is dict and closed == {})
    return result


def make_triangle_diagnostic(db_factory, jwks, *, enabled=False, reviewed_alias=None,
                             reviewed_run_id=None, reviewed_run_sha=None, expires_epoch=None):
    # Existing owner workflow identity unchanged; narrower exact run, immutable
    # workflow source and first attempt. Process-local one-use guard, NOT a
    # durable once-only guarantee across worker restart. A bounded expiry and
    # owner-approved prompt cleanup remain mandatory.
    active = (enabled is True and reviewed_alias == TRIANGLE_ALIAS
              and type(reviewed_run_id) is str and re.fullmatch(r"[1-9][0-9]{0,18}", reviewed_run_id)
              and type(reviewed_run_sha) is str and re.fullmatch(r"[a-f0-9]{40}", reviewed_run_sha)
              and type(expires_epoch) is int and 0 < expires_epoch-time() <= 900 and callable(db_factory))
    required = CLAIMS | {"actor_id":OWNER_ID, "run_id":reviewed_run_id,
                         "sha":reviewed_run_sha, "run_attempt":"1"}
    lock = Lock()
    used = False
    def app(env, start_response):
        nonlocal used
        def reply(status, result):
            body = json.dumps(result, separators=(",",":"), sort_keys=True).encode("ascii")
            start_response(status, [("Content-Type","application/json"), ("Cache-Control","no-store"),
                                    ("X-Content-Type-Options","nosniff"), ("Content-Length",str(len(body)))])
            return [body]
        if not active or not _fork_ready() or time() >= expires_epoch or env.get("PATH_INFO") != ROUTE:
            return reply("404 Not Found", {"status":"not_found"})
        try:
            authorized = _verify(env.get("HTTP_AUTHORIZATION"), jwks, audience=AUDIENCE,
                                 required=required, allow_github_x5t=True)
        except Exception:
            authorized = False
        if authorized is not True:
            return reply("403 Forbidden", {"status":"forbidden"})
        if (env.get("REQUEST_METHOD") != "POST" or env.get("QUERY_STRING", "") != ""
                or env.get("CONTENT_TYPE") != "application/json"
                or env.get("HTTP_TRANSFER_ENCODING") or env.get("HTTP_CONTENT_ENCODING")
                or env.get("CONTENT_LENGTH") != str(len(REQUEST))):
            return reply("400 Bad Request", {"status":"invalid_request"})
        try:
            if env["wsgi.input"].read(len(REQUEST)) != REQUEST:
                return reply("400 Bad Request", {"status":"invalid_request"})
        except Exception:
            return reply("400 Bad Request", {"status":"invalid_request"})
        with lock:
            if used or time() >= expires_epoch:
                return reply("409 Conflict", {"status":"already_attempted"})
            used = True
            if not _fork_ready():
                return reply("503 Service Unavailable", UNKNOWN)
        try:
            with gallery_deadline_scope(monotonic()+40):
                result = _read_snapshot(db_factory())
        except Exception:
            return reply("503 Service Unavailable", UNKNOWN)
        return reply("200 OK", result)
    return app
