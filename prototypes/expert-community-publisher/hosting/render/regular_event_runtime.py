"""Default-off exact Regular event runtime seam, unmounted until all consumers are ready.

Only the trusted native post-commit callback may supply a private stable selector.
The protected receiver reuses the existing event writer's exact claims and transport
budget; its body is only a public locator/commitment, never an authority or a write.
"""
from base64 import b64encode
from hashlib import sha256
from time import monotonic
import os

from expert_media_ingest import MAX_BYTES
from firestore_server import gallery_deadline_scope
from gallery_event_app_sender import ACTOR_ID, FLAG as SENDER_FLAG, SCOPE, make_gallery_event_sender
from regular_event_v2_adapter import _decode, prepare_from_committed, receive_current
from regular_firestore_contract import MAX_REGULAR_PROFILE_BYTES, _hex
from regular_gallery_github_library import verify_library_event_writer
from regular_gallery_github_read import _FixedGithubKeys, _reply

ROUTE = "/api/expert/v2/gallery/library-current-regular-event"
FLAG = "POINTIFY_RENDER_GALLERY_REGULAR_EVENT_V2"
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
