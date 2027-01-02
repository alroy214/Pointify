"""Exact Preview identity, route and HTTP framing shared by the two hosts."""
from hmac import compare_digest
from functools import lru_cache
from io import BytesIO
import os
import re
from threading import Lock
from urllib.parse import parse_qsl, urlsplit

PROJECT = "pointify-community-preview"
ISSUER = "https://securetoken.google.com/" + PROJECT
API_PREFIX = "/api/expert"
BASE = "/v2/community/expert/"
MAX_CONFIRM = 192
MAX_REPLY = 360_000
ROUTES = (
    ("dispatch", "POST", re.compile(r"slots/(?:10|[1-9])/(?:dispatch|dispatch-exact-v1)")),
    ("generation", "POST", re.compile(r"account/generation")),
    ("gallery-erasure", "POST", re.compile(r"account/erasure/gallery-retirement")),
    ("regular-replacement", "POST", re.compile(r"regular/slots/(?:10|[1-9])/(?:replacement-status|replace)")),
    ("regular-finalize", "POST", re.compile(r"regular/slots/(?:10|[1-9])/(?:finalize|reconcile)")),
    ("confirm", "POST", re.compile(r"jobs/[0-9a-f]{64}/publish")),
    ("withdraw", "POST", re.compile(r"jobs/[0-9a-f]{64}/withdraw")),
    ("get", "GET", re.compile(r"(?:catalog|slots/(?:10|[1-9])|jobs/[0-9a-f]{64}(?:/(?:review|acceptance-receipt))?|public/[0-9a-f]{64})")),
)


def enabled():
    return (os.getenv("POINTIFY_V2_PUBLICATION_API") == "1"
            and os.getenv("GOOGLE_CLOUD_PROJECT") == PROJECT
            and not os.getenv("FIRESTORE_EMULATOR_HOST")
            and not os.getenv("FIREBASE_AUTH_EMULATOR_HOST"))


def preview_claims(bearer):
    from google.auth.transport.requests import Request
    from google.oauth2.id_token import verify_firebase_token

    claims = verify_firebase_token(bearer, Request(), audience=PROJECT)
    if claims.get("iss") != ISSUER or claims.get("aud") != PROJECT:
        raise ValueError("unexpected Firebase Preview identity")
    return claims


def project_token(bearer):
    claims = preview_claims(bearer)
    return {"uid": claims.get("sub"), "email_verified": claims.get("email_verified")}


def adc_supplier():
    import google.auth
    from google.auth.transport.requests import Request

    creds, _ = google.auth.default(scopes=("https://www.googleapis.com/auth/datastore",))
    lock = Lock()
    transport = Request()

    def obtain():
        with lock:
            if not creds.valid:
                creds.refresh(transport)
            return creds.token

    return obtain


def client_path(raw, *, allow_rewrite=False):
    if type(raw) is not str or len(raw) > 512 or not raw.startswith("/"):
        return None
    parsed = urlsplit(raw)
    if parsed.scheme or parsed.netloc or parsed.fragment:
        return None
    if not parsed.query and parsed.path.startswith(API_PREFIX + "/v2/"):
        return BASE + parsed.path[len(API_PREFIX + "/v2/"):]
    if allow_rewrite and parsed.path == API_PREFIX and parsed.query:
        pair = parse_qsl(parsed.query, strict_parsing=True, max_num_fields=1)
        if len(pair) == 1 and pair[0][0] == "pointify_route":
            return BASE + pair[0][1]
    return None


def request_shape(path, method, lengths, types, *, transfer=False, encoding=False):
    matches = [(kind, expected) for kind, expected, suffix in ROUTES
               if path is not None and path.startswith(BASE)
               and suffix.fullmatch(path[len(BASE):])]
    if not matches:
        return None, 404, 0
    kind, expected = matches[0]
    if method != expected:
        return kind, 405, 0
    if transfer or encoding:
        return kind, 400, 0
    if kind not in ("confirm", "regular-finalize", "regular-replacement"):
        return kind, 0 if lengths in ([], ["0"]) else 400, 0
    max_length = 1024 if kind == "regular-replacement" else MAX_CONFIRM
    digits = r"[0-9]{1,4}" if kind == "regular-replacement" else r"[0-9]{1,3}"
    if (len(lengths) != 1 or re.fullmatch(digits, lengths[0]) is None
            or not 1 <= int(lengths[0]) <= max_length or types != ["application/json"]):
        return kind, 400, 0
    return kind, 0, int(lengths[0])


def trusted_worker_bearer(raw):
    key = os.getenv("POINTIFY_DISPATCHER_KEY", "")
    return (type(raw) is str and raw.isascii() and 32 <= len(key) <= 256 and key.isascii()
            and compare_digest(raw, "Bearer " + key))


def make_client_wsgi(oauth_token, role, *, worker=None, regular_gallery_credential=None,
                     regular_gallery_event_sender=None, expert_gallery_event_sender=None, firebase_direct=False):
    from pointify_recipe_worker import PreviewFirestore, create_wsgi
    from protected_primary import preview_primary_bridge
    from publication_gateway import make_publication_wsgi
    from trusted_dispatch import DISPATCH, make_dispatch_wsgi

    if type(firebase_direct) is not bool:
        raise ValueError("invalid direct Regular flag")
    if firebase_direct and (role != "backup" or not enabled()
            or expert_gallery_event_sender is not None
            or regular_gallery_event_sender is not None
            or regular_gallery_credential is not None
            or os.getenv("POINTIFY_RENDER_DIRECT_REGULAR_GALLERY") != "1"
            or os.getenv("RENDER") != "true"
            or os.getenv("RENDER_SERVICE_ID") != "srv-dcdmtdnlot8c73926ue0"
            or os.getenv("RENDER_EXTERNAL_URL") != "https://pointify-expert-preview-backup.onrender.com"
            or os.getenv("POINTIFY_REGULAR_FINALIZE_ENABLED") != "1"):
        raise ValueError("direct Regular gate not reviewed")
    db = PreviewFirestore(oauth_token)
    if firebase_direct:
        publication = make_publication_wsgi(
            db, project_token, creator_enrollment=True, direct_credit_projection=True,
            direct_expert_image_projection=True,
        )
    elif expert_gallery_event_sender is not None:
        publication = make_publication_wsgi(db, project_token, post_commit_dispatch=expert_gallery_event_sender)
    else:
        publication = make_publication_wsgi(db, project_token)
    generation = None
    if (role == "backup" and enabled()
            and os.getenv("POINTIFY_PREVIEW_GENERATION_ENROLLMENT") == "1"):
        from generation_enrollment import EnrollmentUnavailable, account_lookup, make_enrollment
        try:
            lookup = account_lookup(os.getenv("POINTIFY_PREVIEW_AUTH_LOOKUP_KEY"))
        except EnrollmentUnavailable:
            pass  # Misconfiguration leaves only this route off.
        else:
            generation = make_enrollment(db, preview_claims, lookup)
    gallery_erasure = None
    if firebase_direct and os.getenv("POINTIFY_RENDER_GALLERY_ERASURE_RETIREMENT_V1") == "1":
        from time import monotonic
        from firestore_server import Firestore
        from generation_enrollment import EnrollmentUnavailable, account_lookup
        from native_gallery_erasure import make_native_gallery_erasure_wsgi
        try:
            lookup = account_lookup(os.getenv("POINTIFY_PREVIEW_AUTH_LOOKUP_KEY"))
        except EnrollmentUnavailable:
            pass
        else:
            def erasure_db(uid):
                return Firestore(PROJECT, oauth_token=oauth_token, gallery_erasure_uid=uid,
                                 gallery_erasure_deadline=monotonic()+40)
            gallery_erasure = make_native_gallery_erasure_wsgi(erasure_db, preview_claims, lookup, enabled=True)
    regular = None
    if role == "backup" and enabled() and os.getenv("POINTIFY_REGULAR_FINALIZE_ENABLED") == "1":
        from firestore_server import Firestore
        from regular_publication_mount import make_regular_wsgi, staged_renderer
        renderer = staged_renderer(os.getenv("POINTIFY_RENDER_REGULAR_PNG_CAIRO_SHA256"))
        if renderer is not None:
            if firebase_direct:
                # The native Regular finalize/reconcile lane now admits exactly
                # verified public content directly, never dispatches a GitHub event.
                regular_options = {"firebase_direct": True, "creator_enrollment": True}
                if os.getenv("POINTIFY_PREVIEW_REGULAR_REPLACEMENT") == "1":
                    regular_options["replacement_enabled"] = True
            else:
                regular_dispatch = regular_gallery_event_sender
                if regular_dispatch is None and regular_gallery_credential is not None:
                    from regular_gallery_dispatch import make_regular_gallery_dispatch
                    regular_dispatch = make_regular_gallery_dispatch(regular_gallery_credential)
                regular_options = {"post_commit_dispatch": regular_dispatch}
                if os.getenv("POINTIFY_PREVIEW_REGULAR_REPLACEMENT") == "1" and regular_dispatch is not None:
                    regular_options["replacement_enabled"] = True
            regular = make_regular_wsgi(Firestore(PROJECT, oauth_token=oauth_token), preview_claims,
                                        renderer, **regular_options)
    worker_enabled = os.getenv("POINTIFY_WORKER_ENABLED") == "1"

    @lru_cache(maxsize=1)
    def configured_worker():
        return worker or create_wsgi(oauth_token)

    def dispatch_to_worker(env, start):
        return configured_worker()(env, start)

    @lru_cache(maxsize=1)
    def dispatcher():
        return make_dispatch_wsgi(db, project_token, dispatch_to_worker,
                                  role=role, dispatcher_key=os.environ["POINTIFY_DISPATCHER_KEY"],
                                  primary_bridge=preview_primary_bridge() if role == "backup" else None)

    def app(env, start):
        if env.get("PATH_INFO") == BASE + "account/erasure/gallery-retirement":
            if gallery_erasure is None:
                start("404 Not Found", [("Cache-Control", "no-store"), ("Content-Length", "0")])
                return [b""]
            return gallery_erasure(env,start)
        if env.get("PATH_INFO") == BASE + "account/generation":
            if generation is None:
                start("404 Not Found", [("Cache-Control", "no-store"), ("Content-Length", "0")])
                return [b""]
            return generation(env, start)
        if re.fullmatch(BASE + r"regular/slots/(?:10|[1-9])/(?:finalize|reconcile|replacement-status|replace)", env.get("PATH_INFO", "")):
            if regular is None:
                start("404 Not Found", [("Cache-Control", "no-store"), ("Content-Length", "0")])
                return [b""]
            return regular(env, start)
        if DISPATCH.fullmatch(env.get("PATH_INFO", "")):
            if not worker_enabled:
                body = b'{"status":"worker_disabled"}'
                start("503 Service Unavailable", [("Content-Type", "application/json"),
                       ("Cache-Control", "no-store"), ("Content-Length", str(len(body)))])
                return [body]
            return dispatcher()(env, start)
        return publication(env, start)

    return app


def client_env(method, path, payload, bearer):
    return {"REQUEST_METHOD": method, "PATH_INFO": path, "CONTENT_TYPE": "application/json",
            "CONTENT_LENGTH": str(len(payload)), "HTTP_AUTHORIZATION": bearer,
            "wsgi.input": BytesIO(payload)}
