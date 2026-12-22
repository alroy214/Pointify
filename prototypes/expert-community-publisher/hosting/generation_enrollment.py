"""Default-off Pointify Preview generation enrollment; emits no account metadata."""
from hashlib import sha256
import json
import re
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, Request, build_opener

_UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_API_KEY = re.compile(r"AIza[A-Za-z0-9_-]{35}")
_JWT = re.compile(r"[A-Za-z0-9_-]{1,3072}\.[A-Za-z0-9_-]{1,4096}\.[A-Za-z0-9_-]{1,2048}")
_LOOKUP = "https://identitytoolkit.googleapis.com/v1/accounts:lookup"
_MAX_RESPONSE = 32_768
_TRUE = {"booleanValue": True}


class LookupDenied(Exception):
    """Invalid, disabled or revoked account."""


class EnrollmentUnavailable(Exception):
    """Missing independent authorization or mismatching prior generation."""


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *_args, **_kw):
        return None


def account_lookup(key):
    """Use the same user's ID token, never an admin Auth lookup or client-supplied key."""
    if type(key) is not str or _API_KEY.fullmatch(key) is None:
        raise EnrollmentUnavailable
    endpoint = _LOOKUP + "?" + urlencode({"key": key})
    opener = build_opener(_NoRedirect())

    def lookup(token):
        req = Request(endpoint, json.dumps({"idToken": token}).encode("ascii"),
                      {"Content-Type": "application/json", "Accept": "application/json"})
        try:
            with opener.open(req, timeout=5) as response:
                result = response.read(_MAX_RESPONSE + 1)
        except HTTPError as exc:
            if exc.code in (400, 401):
                raise LookupDenied from None
            raise EnrollmentUnavailable from None
        if len(result) > _MAX_RESPONSE:
            raise EnrollmentUnavailable
        try:
            return json.loads(result)
        except (ValueError, UnicodeError):
            raise EnrollmentUnavailable from None
    return lookup


def _positive_time(value):
    if type(value) is not str or re.fullmatch(r"[1-9][0-9]{0,15}", value) is None:
        raise LookupDenied
    return int(value)


def verified_generation(claims, lookup_result):
    uid = claims.get("sub")
    auth_time = claims.get("auth_time")
    issued = claims.get("iat")
    if (type(uid) is not str or _UID.fullmatch(uid) is None
            or claims.get("email_verified") is not True
            or type(auth_time) is not int or type(issued) is not int
            or not 0 < auth_time <= issued):
        raise LookupDenied
    users = lookup_result.get("users") if type(lookup_result) is dict else None
    if type(users) is not list or len(users) != 1 or type(users[0]) is not dict:
        raise LookupDenied
    user = users[0]
    disabled = user.get("disabled", False)  # Unset bool is false in the Firebase response.
    if (user.get("localId") != uid or user.get("emailVerified") is not True
            or disabled is not False or user.get("tenantId") or claims.get("firebase", {}).get("tenant")):
        raise LookupDenied
    created = _positive_time(user.get("createdAt"))
    if created // 1000 > auth_time:
        raise LookupDenied
    valid_since = user.get("validSince")
    if valid_since is not None and valid_since != "0" and _positive_time(valid_since) > auth_time:
        raise LookupDenied
    return uid, created


def _records(rows, paths):
    records = {}
    for row in rows:
        if "found" in row and "missing" not in row:
            doc = row["found"]
            name = doc.get("name")
            value = doc.get("fields", {})
        elif "missing" in row and "found" not in row:
            name, value = row["missing"], None
        else:
            raise EnrollmentUnavailable
        if name not in paths or name in records or (value is not None and type(value) is not dict):
            raise EnrollmentUnavailable
        records[name] = value
    if set(records) != set(paths):
        raise EnrollmentUnavailable
    return records


def provision(db, uid, created, *, apply=True):
    """Create one immutable generation only while same-UID cleanup is absent."""
    if type(apply) is not bool:
        raise EnrollmentUnavailable
    if type(uid) is not str or _UID.fullmatch(uid) is None or type(created) is not int or created <= 0:
        raise EnrollmentUnavailable
    key = sha256(("pointify-preview-erasure:" + uid).encode()).hexdigest()
    config = db.path("config/privateBackup")
    generation = db.path("communityAccountErasureAccountGenerations/" + uid)
    fences = [db.path(collection + "/" + slot) for collection in (
        "communityAccountErasureOperations", "communityAccountErasureOwnerFences"
    ) for slot in (key, key.upper())]
    paths = [config, generation, *fences]
    txn = db.request("beginTransaction", {})["transaction"]
    committed = False
    try:
        docs = _records(db.request("batchGet", {"documents": paths, "transaction": txn}), paths)
        if any(docs[path] is not None for path in fences):
            raise EnrollmentUnavailable
        flags = docs[config] or {}
        if flags.get("enabled") != _TRUE or flags.get("namedProfilesEnabled") != _TRUE:
            raise EnrollmentUnavailable
        field = {"integerValue": str(created)}
        current = docs[generation]
        if current is not None:
            if current.get("createdAtMs") != field:
                raise EnrollmentUnavailable
            return "already-present"  # Existing generation is never rewritten.
        if not apply:
            return "missing"
        db.request("commit", {"transaction": txn, "writes": [{
            "update": {"name": generation, "fields": {"createdAtMs": field}},
            "currentDocument": {"exists": False},
        }]})
        committed = True
        return "created"
    finally:
        if not committed:
            try:
                db.request("rollback", {"transaction": txn})
            except Exception:
                pass


def make_enrollment(db, verify, lookup):
    def response(start, status):
        start(status, [("Cache-Control", "no-store"), ("Content-Length", "0")])
        return [b""]

    def app(env, start):
        if env.get("REQUEST_METHOD") != "POST":
            return response(start, "405 Method Not Allowed")
        if env.get("CONTENT_LENGTH") not in (None, "", "0"):
            return response(start, "400 Bad Request")
        raw = env.get("HTTP_AUTHORIZATION", "")
        if (type(raw) is not str or not raw.startswith("Bearer ")
                or _JWT.fullmatch(raw[7:]) is None):
            return response(start, "401 Unauthorized")
        token = raw[7:]
        try:
            claims = verify(token)  # Host callback pins signature, audience and issuer.
        except Exception:
            return response(start, "401 Unauthorized")
        if claims.get("email_verified") is not True:
            return response(start, "403 Forbidden")
        try:
            uid, created = verified_generation(claims, lookup(token))
            provision(db, uid, created)
        except LookupDenied:
            return response(start, "403 Forbidden")
        except Exception:
            return response(start, "503 Service Unavailable")
        return response(start, "204 No Content")
    return app
