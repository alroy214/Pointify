"""Default-off exact Regular event runtime seam, unmounted until all consumers are ready.

Only the trusted native post-commit callback may supply a private stable selector.
The protected receiver reuses the existing event writer's exact claims and transport
budget; its body is only a public locator/commitment, never an authority or a write.
"""
from base64 import b64encode
from hashlib import sha256
from time import monotonic
import os
import re

from expert_media_ingest import MAX_BYTES
from firestore_server import gallery_deadline_scope
from gallery_event_app_sender import ACTOR_ID, FLAG as SENDER_FLAG, SCOPE, make_gallery_event_sender
from regular_event_v2_adapter import _decode, prepare_from_committed, receive_current
from regular_downstream_outcome import (HISTORICAL_WIRE_SHA256, HISTORICAL_SOURCE,
    claim_verified_owner_redrive, claim_verified_historical_owner_redrive,
    TRIANGLE_SOURCE, triangle_exact_event, claim_verified_triangle_owner_redrive,
    DIAMOND_SOURCE, diamond_exact_wire, claim_verified_diamond_owner_redrive)
from regular_firestore_contract import (MAX_REGULAR_PROFILE_BYTES, CommittedRegularChoice,
    CommittedRegularDispatch, _hex, _observe_regular_delivery)
from regular_gallery_github_library import verify_library_event_writer
from regular_gallery_github_read import _FixedGithubKeys, _reply

ROUTE = "/api/expert/v2/gallery/library-current-regular-event"
FLAG = "POINTIFY_RENDER_GALLERY_REGULAR_EVENT_V2"
TYPED_SENDER_FLAG = "POINTIFY_RENDER_GALLERY_REGULAR_EVENT_V2_TYPED_SENDER"
HISTORICAL_REVIEWED_SOURCE = "POINTIFY_RENDER_GALLERY_HISTORICAL_CURRENT_REDRIVE_SOURCE"
TRIANGLE_REVIEWED_SOURCE = "POINTIFY_RENDER_GALLERY_TRIANGLE_BEGIN_FAILURE_REDRIVE_SOURCE"
DIAMOND_REVIEWED_SOURCE = "POINTIFY_RENDER_GALLERY_DIAMOND_BEGIN_FAILURE_REDRIVE_SOURCE"
_READ_SECONDS = 40
_MAX_REQUEST = 768


def _enabled(env, preview_enabled):
    return (preview_enabled is True and env.get(FLAG) == "1" and env.get(SENDER_FLAG) == "1"
            and all(env.get(key) == value for key, value in SCOPE.items())
            and env.get("GOOGLE_CLOUD_PROJECT") == "pointify-community-preview"
            and not env.get("FIRESTORE_EMULATOR_HOST") and not env.get("FIREBASE_AUTH_EMULATOR_HOST"))


def _post_commit(db, exact_sender):
    def dispatch(event):
        if (type(event) is not dict or set(event) != {"kind", "stableId"}
                or event["kind"] != "regular" or not _hex(event["stableId"])):
            return False
        try:
            with gallery_deadline_scope(monotonic() + _READ_SECONDS):
                result = prepare_from_committed(db, event["stableId"], enabled=True)
            # No fallback to the broad legacy wake on ambiguity or a retired
            # source. Activation requires an independently reviewed retirement lane.
            return exact_sender(result) is True
        except Exception:
            return False
    return dispatch


def configured_exact_regular_sender(db, env=None, *, preview_enabled=False):
    env = os.environ if env is None else env
    if not _enabled(env, preview_enabled):
        return None
    return _post_commit(db, make_gallery_event_sender(exact_regular=True))


def _typed_post_commit(db, exact_sender, retirement_sender, *, proof_db_factory=None,
                       historical_source=None, historical_preflight=None, write_db_factory=None,
                       triangle_source=None, triangle_preflight=None,
                       diamond_source=None, diamond_preflight=None):
    """Route only the private chosen pending revision, no exception fallback."""
    def proof_db():
        return db if proof_db_factory is None else proof_db_factory()

    def dispatch(choice):
        if (type(choice) is not CommittedRegularChoice or not _hex(choice.stable)
                or not callable(exact_sender) or not callable(retirement_sender)):
            return False
        try:
            if choice.visibility == "current":
                with gallery_deadline_scope(monotonic() + _READ_SECONDS):
                    result = prepare_from_committed(proof_db(), choice.stable, enabled=True, expected_choice=choice)
                return exact_sender(result) is True
            if choice.visibility == "retired":
                # Positive fresh retirement proof for the same chosen row only.
                # Preserve the established legacy retirement wake, rather than
                # treating a failed/ambiguous current preparation as retirement.
                with gallery_deadline_scope(monotonic() + _READ_SECONDS):
                    scoped_db = proof_db()
                    same = scoped_db.transact(lambda tx: (choice.matches_pending(
                        _observe_regular_delivery(scoped_db, tx, choice.stable), choice.stable), []), read_only=True)
                if same is not True:
                    return False
                return retirement_sender({"kind":"regular", "stableId":choice.stable}) is True
        except Exception:
            return False
        return False
    def owner_redrive(stable):
        # Only the authenticated existing-incarnation owner finalize calls this.
        # No mutation or dispatch occurs before a single durable claim is consumed.
        if not _hex(stable) or not callable(exact_sender) or not callable(write_db_factory):
            return None
        try:
            with gallery_deadline_scope(monotonic() + _READ_SECONDS):
                scoped = proof_db()
                candidate = prepare_from_committed(scoped, stable, enabled=True)
                raw = candidate.dispatch_inputs()["event"]
                historic = (historical_source is not None and type(raw) is str and raw.isascii()
                            and sha256(raw.encode("ascii")).hexdigest() == HISTORICAL_WIRE_SHA256)
                triangle = (not historic and triangle_source == TRIANGLE_SOURCE and triangle_exact_event(candidate))
                diamond = (not historic and not triangle and diamond_source is not None and diamond_exact_wire(raw))
                if historic or triangle or diamond:
                    if historic:
                        preflight, source = historical_preflight, historical_source
                    elif triangle:
                        preflight, source = triangle_preflight, triangle_source
                    else:
                        preflight, source = diamond_preflight, diamond_source
                    if not callable(preflight):
                        return None
                    # External terminal-run and absence proof occurs BEFORE the one-use CAS.
                    recheck_after_claim = preflight(raw, source, proof_db)
                    if not callable(recheck_after_claim):
                        return None
            # The proof scope is strictly read-only. A separate exact bounded
            # writer rechecks the same current source and atomically consumes the CAS.
            writer = write_db_factory(raw)
            if historic:
                claimed = claim_verified_historical_owner_redrive(writer, stable, raw, historical_source)
            elif triangle:
                claimed = claim_verified_triangle_owner_redrive(writer, stable, raw, triangle_source)
            elif diamond:
                claimed = claim_verified_diamond_owner_redrive(writer, stable, raw, diamond_source)
            else:
                claimed = claim_verified_owner_redrive(writer, stable, raw)
        except Exception:
            return None  # no confirmed grant; existing accepted/pending logic remains
        try:
            with gallery_deadline_scope(monotonic() + _READ_SECONDS):
                fresh = prepare_from_committed(proof_db(), stable, enabled=True)
                if fresh.dispatch_inputs() != claimed.dispatch_inputs() or fresh.dispatch_inputs()["event"] != raw:
                    return "pending"
            # Full absence was double-bracketed before claim. Fresh exact source
            # above plus terminal old-run/current-ref recheck protects dispatch;
            # the protected workflow independently rechecks live target writes.
            if (historic or triangle or diamond) and recheck_after_claim() is not True:
                return "pending"
            # One outbound attempt only. Unknown/rejected outcomes remain consumed.
            accepted = exact_sender(fresh) is True
            print("pointify-regular-downstream-redrive phase=" + ("accepted" if accepted else "pending"), flush=True)
            return "accepted" if accepted else "pending"
        except Exception:
            return "pending"

    return CommittedRegularDispatch(dispatch, owner_redrive)


def configured_typed_regular_sender(db, retirement_sender, env=None, *, preview_enabled=False, proof_db_factory=None, write_db_factory=None):
    """Separate gated typed sender; the proof factory opens only inside its read scope."""
    env = os.environ if env is None else env
    if (not _enabled(env, preview_enabled) or env.get(TYPED_SENDER_FLAG) != "1"
            or env.get("POINTIFY_RENDER_GALLERY_LIBRARY_OIDC_V1") != "1"
            or env.get("POINTIFY_RENDER_GALLERY_EVENT_LIBRARY_OIDC_V1") != "1"
            or not callable(retirement_sender) or (proof_db_factory is not None and not callable(proof_db_factory))
            or (write_db_factory is not None and not callable(write_db_factory))
            or (db is None and proof_db_factory is None)):
        return None
    approved = env.get(HISTORICAL_REVIEWED_SOURCE)
    historical_source = (approved if type(approved) is str and re.fullmatch(r"[a-f0-9]{40}", approved)
                         and approved != HISTORICAL_SOURCE
                         and env.get("POINTIFY_RENDER_GALLERY_CURRENT_REGULAR_REVIEW_V1") == "1" else None)
    triangle_source = (TRIANGLE_SOURCE if env.get(TRIANGLE_REVIEWED_SOURCE) == TRIANGLE_SOURCE
                       and env.get("POINTIFY_RENDER_GALLERY_CURRENT_REGULAR_REVIEW_V1") == "1"
                       and env.get("POINTIFY_RENDER_GALLERY_CURRENT_CONTENTS_READ_V1") == "1" else None)
    diamond_approved = env.get(DIAMOND_REVIEWED_SOURCE)
    diamond_source = (diamond_approved if type(diamond_approved) is str
                      and re.fullmatch(r"[a-f0-9]{40}", diamond_approved)
                      and diamond_approved != DIAMOND_SOURCE
                      and env.get("POINTIFY_RENDER_GALLERY_CURRENT_REGULAR_REVIEW_V1") == "1"
                      and env.get("POINTIFY_RENDER_GALLERY_CURRENT_CONTENTS_READ_V1") == "1" else None)
    def historical_preflight(raw, source, open_db):
        # Lazy import avoids the existing receiver -> runtime dependency cycle.
        from gallery_event_review_receiver import PublicGithub, prove_historical_prewrite_absence
        def native(wire):
            with gallery_deadline_scope(monotonic() + _READ_SECONDS):
                return _result(receive_current(open_db(), wire, enabled=True))
        return prove_historical_prewrite_absence(raw, source, native, PublicGithub())
    def triangle_preflight(raw, source, open_db):
        from gallery_event_review_receiver import PublicGithub, prove_triangle_begin_failure_absence
        def native(wire):
            with gallery_deadline_scope(monotonic() + _READ_SECONDS):
                return _result(receive_current(open_db(), wire, enabled=True))
        return prove_triangle_begin_failure_absence(raw, source, native, PublicGithub())
    def diamond_preflight(raw, source, open_db):
        from gallery_event_review_receiver import PublicGithub, prove_diamond_begin_failure_absence
        def native(wire):
            with gallery_deadline_scope(monotonic() + _READ_SECONDS):
                return _result(receive_current(open_db(), wire, enabled=True))
        return prove_diamond_begin_failure_absence(raw, source, native, PublicGithub())
    return _typed_post_commit(db, make_gallery_event_sender(exact_regular=True), retirement_sender,
                              proof_db_factory=proof_db_factory, historical_source=historical_source,
                              historical_preflight=historical_preflight if historical_source else None,
                              write_db_factory=write_db_factory, triangle_source=triangle_source,
                              triangle_preflight=triangle_preflight if triangle_source else None,
                              diamond_source=diamond_source,
                              diamond_preflight=diamond_preflight if diamond_source else None)


def _request(env):
    length = env.get("CONTENT_LENGTH")
    if (env.get("REQUEST_METHOD") != "POST" or env.get("QUERY_STRING", "")
            or env.get("CONTENT_TYPE") != "application/json" or env.get("HTTP_TRANSFER_ENCODING")
            or env.get("HTTP_CONTENT_ENCODING") or type(length) is not str or not length.isascii()
            or not length.isdecimal() or len(length) > 3 or not 1 <= int(length) <= _MAX_REQUEST):
        raise ValueError("invalid request")
    raw = env["wsgi.input"].read(int(length))
    if type(raw) is not bytes or len(raw) != int(length):
        raise ValueError("invalid request")
    wire = raw.decode("ascii")
    _decode(wire)
    return wire


def _result(event):
    payload = {"schema": 2, "kind": "current-regular-event", "locator": event.locator.wake(),
               "event": event.envelope.wire(), "metadata": event.metadata}
    for kind, content, limit in (("png", event.png, MAX_BYTES),
                                 ("profile", event.profile, MAX_REGULAR_PROFILE_BYTES)):
        if type(content) is not bytes or not 1 <= len(content) <= limit:
            raise ValueError("unavailable")
        payload[kind + "Sha256"] = sha256(content).hexdigest()
        payload[kind + "Base64"] = b64encode(content).decode("ascii")
    return payload


def _make_exact_receiver(db_factory, jwks, *, enabled=False):
    def app(env, start):
        if enabled is not True or env.get("PATH_INFO") != ROUTE:
            return _reply(start, "404 Not Found", {"status": "not_found"})
        # No generic event-writer POST grant. Only this bounded, read-only path
        # after the same exact App actor, audience, workflow/ref and env proof.
        if not verify_library_event_writer(env.get("HTTP_AUTHORIZATION"), jwks, trusted_app_actor_id=ACTOR_ID):
            return _reply(start, "403 Forbidden", {"status": "forbidden"})
        try:
            wire = _request(env)
        except Exception:
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        try:
            with gallery_deadline_scope(monotonic() + _READ_SECONDS):
                payload = _result(receive_current(db_factory(), wire, enabled=True))
        except Exception:
            return _reply(start, "503 Service Unavailable", {"status": "unavailable"})
        return _reply(start, "200 OK", payload)
    return app


def configured_exact_regular_receiver(db_factory, env=None, *, preview_enabled=False):
    env = os.environ if env is None else env
    enabled = _enabled(env, preview_enabled)
    return _make_exact_receiver(db_factory, _FixedGithubKeys() if enabled else None, enabled=enabled)
