"""Unmounted, default-off HTTP adapter for native Preview reporting.

No live router, credential factory, transport, or client is installed here.
The caller must prove private scope, actual service identity, ingress controls
and exclusive native sender before explicitly enabling this adapter.
"""
import json
import re
from time import monotonic

from report_submission import submit_report
from report_notification_delivery import _uid_from_claims

FLAG = "POINTIFY_RENDER_REPORT_SUBMISSION_V1"
PATH = "/api/expert/v2/reports/submit"
PROJECT = "pointify-community-preview"
MAX_BODY = 512
BODY_TIMEOUT_SECONDS = 3
FIELDS = {"designId", "reason", "action"}
BEARER = re.compile(r"Bearer [A-Za-z0-9._-]{1,8192}")
LENGTH = re.compile(r"[1-9][0-9]{0,2}")
STATUS = {
    "completed": ("200 OK", "completed"),
    "saved_pending": ("202 Accepted", "saved_pending"),
    "existing_untracked": ("409 Conflict", "existing"),
    "waiting": ("409 Conflict", "waiting"),
    "missing": ("404 Not Found", "missing"),
    "rate_limited": ("429 Too Many Requests", "retry"),
    "rejected": ("403 Forbidden", "rejected"),
}


def _reply(start_response, status, code):
    out = json.dumps({"status": code}, separators=(",", ":")).encode("ascii")
    start_response(status, [("Content-Type", "application/json"), ("Content-Length", str(len(out))),
                            ("Cache-Control", "no-store"), ("X-Content-Type-Options", "nosniff")])
    return [out]


def _same_keys(pairs):
    row = {}
    for key, value in pairs:
        if key in row:
            raise ValueError("duplicate field")
        row[key] = value
    return row


def make_report_adapter(env, *, activation_attested=False, legacy_ingest_active=True,
                        dependency_factory=None, admission=None, bounded_body_reader=None, test_plan=None):
    """Return no route unless every explicit activation condition is met.

    admission is a trusted, independently enforced distributed ingress gate
    (not a client assertion). It must bound malformed and unauthenticated
    requests before body/auth processing, across replicas. No default admits.
    The trusted factory returns submit_report's server-side dependencies.
    Neither the route nor configuration may come from a client request.
    """
    if (env.get(FLAG) != "1" or env.get("POINTIFY_V2_PUBLICATION_API") != "1"
            or env.get("GOOGLE_CLOUD_PROJECT") != PROJECT
            or any(env.get(k) for k in ("FIRESTORE_EMULATOR_HOST", "FIREBASE_AUTH_EMULATOR_HOST"))
            or activation_attested is not True or legacy_ingest_active is not False
            or not callable(dependency_factory) or not callable(admission)
            or not callable(bounded_body_reader)):
        return None
    dependencies = dependency_factory()
    required = {"db", "key", "scope", "verify_claims", "acquire_token", "post_issue",
                "read_issue", "reconcile_issue", "clock"}
    if type(dependencies) is not dict or set(dependencies) != required:
        raise ValueError("exact report dependencies required")

    def route(environ, start_response):
        if environ.get("PATH_INFO") != PATH:
            return _reply(start_response, "404 Not Found", "missing")
        try:
            if admission() is not True:
                return _reply(start_response, "429 Too Many Requests", "retry")
        except Exception:
            return _reply(start_response, "503 Service Unavailable", "waiting")
        if environ.get("REQUEST_METHOD") != "POST":
            return _reply(start_response, "405 Method Not Allowed", "rejected")
        length = environ.get("CONTENT_LENGTH", "")
        auth = environ.get("HTTP_AUTHORIZATION", "")
        if (environ.get("QUERY_STRING", "") or environ.get("CONTENT_TYPE") != "application/json"
                or any(k in environ for k in ("HTTP_CONTENT_ENCODING", "HTTP_TRANSFER_ENCODING",
                    "TRANSFER_ENCODING", "HTTP_CONTENT_LENGTH", "HTTP_CONTENT_TYPE"))
                or type(length) is not str or not LENGTH.fullmatch(length) or int(length) > MAX_BODY
                or type(auth) is not str or not BEARER.fullmatch(auth)):
            return _reply(start_response, "400 Bad Request", "rejected")
        # Verify exactly once before touching request bytes; the cached result
        # is bound to this same exact signed token and never supplied by clients.
        verified = {}
        def claims_once(token):
            result = dependencies["verify_claims"](token)
            verified["token"], verified["claims"] = token, result
            return result
        if _uid_from_claims(auth, claims_once) is None:
            return _reply(start_response, "403 Forbidden", "rejected")
        def verified_claims(token):
            if token != verified.get("token"):
                raise ValueError("authorization changed")
            return verified["claims"]
        try:
            # Trusted adapter must enforce this absolute monotonic deadline,
            # not merely observe it after a potentially unbounded WSGI read.
            deadline = monotonic() + BODY_TIMEOUT_SECONDS
            raw = bounded_body_reader(environ, int(length), deadline)
            if monotonic() > deadline:
                raise ValueError("body deadline")
            if type(raw) is not bytes or len(raw) != int(length):
                raise ValueError("body framing")
            data = json.loads(raw.decode("utf-8"), object_pairs_hook=_same_keys)
            if (type(data) is not dict or set(data) != FIELDS
                    or any(type(v) is not str for v in data.values())
                    or data["action"] not in ("submit", "recover")):
                raise ValueError("exact request required")
        except (ValueError, TypeError, KeyError, UnicodeError, OSError):
            return _reply(start_response, "400 Bad Request", "rejected")
        try:
            outcome = submit_report(auth, data["designId"], data["reason"], data["action"],
                                    raw_body_size=len(raw), **{**dependencies, "verify_claims": verified_claims,
                                        **({"test_plan": test_plan} if test_plan is not None else {})})
        except Exception:
            outcome = "waiting"
        status, code = STATUS.get(outcome, ("503 Service Unavailable", "waiting"))
        return _reply(start_response, status, code)

    return route
