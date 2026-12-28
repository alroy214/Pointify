"""Event-only, fail-closed delivery of authenticated Preview reports to a private queue."""
from datetime import datetime, timezone
from hashlib import sha256
import json
import re
from secrets import token_hex
from time import time
from urllib.request import Request, build_opener, HTTPRedirectHandler

PATH = "/api/expert/v2/community/report"
REASONS = frozenset(("spam", "abuse", "copyright", "unsafe_design", "other"))
REPO = "alroy214/Pointify-Moderation"
APP_ID = "6425852"
INSTALLATION = "198338031"
KEY_FILE = "/etc/secrets/pointify-reports.pem"
RENDER_SERVICE = "srv-dcdmtdnlot8c73926ue0"
API = "https://api.github.com"
ISSUE_URL = API + "/repos/" + REPO + "/issues"
REFERENCE = re.compile(r"[a-f0-9]{32}")
IDENTIFIER = re.compile(r"[A-Za-z0-9_-]{1,128}")
MARKER = re.compile(r"[A-Za-z0-9_-]{1,200}")
MAX_DAY = 5


class ReportRejected(Exception):
    pass


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def _ref_marker(ref):
    if type(ref) is not str or REFERENCE.fullmatch(ref) is None:
        raise ReportRejected()
    return "<!-- pointify-report:" + ref + " -->"


def issue_body(ref, reason, permalink=None):
    if reason not in REASONS:
        raise ReportRejected()
    # Optional public URL can only come from a verified server-side mapping.
    # Until that mapping is mounted, the opaque ref keeps the report actionable
    # without leaking private Firestore IDs or fabricating a marker page.
    body = "Reason: " + reason + "\nReference: " + ref
    if permalink is not None:
        # Only the canonical public GitHub Pages marker route is admitted by a
        # future exact resolver; no default path or user input can supply it.
        if not isinstance(permalink, str) or not re.fullmatch(
                r"https://alroy214\.github\.io/Pointify/[A-Za-z0-9/_-]{1,160}", permalink):
            raise ReportRejected()
        body += "\nMarker: " + permalink
    return body + "\n\n" + _ref_marker(ref)


def _digest(*parts):
    return sha256(json.dumps(parts, separators=(",", ":")).encode()).hexdigest()


def _confirmed(issue, ref):
    if type(issue) is not dict or type(issue.get("number")) is not int or issue["number"] < 1:
        return None
    number = issue["number"]
    if issue.get("html_url") != "https://github.com/" + REPO + "/issues/" + str(number):
        return None
    if type(issue.get("body")) is not str or _ref_marker(ref) not in issue["body"]:
        return None
    if not any(type(p) is dict and p.get("login") == "alroy214" for p in issue.get("assignees", []) or []):
        return None
    return number


def _account_birth(db, tx, uid):
    from firestore_server import native_erasure_operation_path

    parent, erase = native_erasure_operation_path(uid)
    owner_key = sha256(uid.encode("ascii")).hexdigest()
    birth, *gates = db.read(
        tx, ("communityAccountErasureAccountGenerations", uid),
        (parent, erase), (parent, erase.upper()),
        ("communityAccountErasureOwnerFences", erase), ("communityAccountErasureOwnerFences", erase.upper()),
        ("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid),
        ("communityAccountVisibility", owner_key), require_complete=True,
    )
    if (birth is None or any(row is not None for row in gates[:4])
            or any(row is not None and row.fields.get("state") != "visible" for row in gates[4:])):
        raise ReportRejected()
    generation = birth.fields.get("createdAtMs")
    if type(generation) is not int or not 0 < generation < 10**15:
        raise ReportRejected()
    return generation


def verify_public_regular(db, tx, marker, source):
    from firestore_server import Timestamp
    from regular_firestore_contract import read_current_regular_catalog_assets
    from firebase_library_legacy_witness import read_legacy_public_regular_witness
    from firebase_gallery_catalog import timestamp

    d = source.fields
    published = d.get("publishedAt")
    if type(published) is not Timestamp:
        raise ReportRejected()
    stable = sha256(("pointify-regular-private-slot-v1\n" + marker).encode("ascii")).hexdigest()
    head, binding = db.read(tx, ("regularGalleryHeads", marker),
                            ("regularGalleryStableSlots", stable), require_complete=True)
    if head is not None or binding is not None:
        mask = ("status", "ownerUid", "publishedAt", "hasImage", "version", "pointer", "title")
        catalog = {key: d[key] for key in mask if key in d}
        proof = read_current_regular_catalog_assets(db, tx, marker, source_version=source.version,
                    published_at=published.value, catalog_fields=catalog)
        if proof.get("visibility") != "current":
            raise ReportRejected()
    else:
        # Only explicit absence of both native bindings permits legacy proof.
        witness = read_legacy_public_regular_witness(db, tx, marker)
        if (witness is None or timestamp(witness.source_version) != timestamp(source.version)
                or witness.published_at is None or timestamp(witness.published_at) != timestamp(published.value)):
            raise ReportRejected()


class GitHubReports:
    def __init__(self, key_path=KEY_FILE, opener=None, now=time):
        self.key_path = key_path
        self.opener = opener or build_opener(NoRedirect())
        self.now = now

    def _request(self, url, token, payload=None):
        headers = {"Authorization": "Bearer " + token,
                   "Accept": "application/vnd.github+json",
                   "X-GitHub-Api-Version": "2026-03-10",
                   "Content-Type": "application/json", "User-Agent": "Pointify-Reports"}
        data = None if payload is None else json.dumps(payload, separators=(",", ":")).encode()
        req = Request(url, data=data, headers=headers, method="GET" if data is None else "POST")
        with self.opener.open(req, timeout=4) as response:
            if response.geturl() != url or response.status not in (200, 201):
                raise ReportRejected()
            wire = response.read(1_048_577)
            if len(wire) > 1_048_576:
                raise ReportRejected()
            return json.loads(wire)

    def token(self):
        import jwt
        with open(self.key_path, "rb") as handle:
            key = handle.read(16_385)
        if not (512 <= len(key) <= 16_384):
            raise ReportRejected()
        at = int(self.now())
        assertion = jwt.encode({"iss": APP_ID, "iat": at - 30, "exp": at + 300}, key, algorithm="RS256")
        obj = self._request(API + "/app/installations/" + INSTALLATION + "/access_tokens", assertion,
                            {"repositories": ["Pointify-Moderation"], "permissions": {"issues": "write"}})
        if obj.get("permissions") not in ({"issues": "write"}, {"issues": "write", "metadata": "read"}):
            raise ReportRejected()
        repos = obj.get("repositories")
        if (not isinstance(repos, list) or len(repos) != 1 or type(repos[0]) is not dict
                or repos[0].get("full_name") != REPO or repos[0].get("private") is not True):
            raise ReportRejected()
        token = obj.get("token")
        if type(token) is not str or not re.fullmatch(r"ghs_[A-Za-z0-9_.-]{16,4092}", token):
            raise ReportRejected()
        return token

    def create(self, token, ref, reason, permalink=None):
        issue = self._request(ISSUE_URL, token, {"title": "Pointify Community report",
                            "body": issue_body(ref, reason, permalink), "assignees": ["alroy214"]})
        return _confirmed(issue, ref)

    def reconcile(self, token, ref):
        # A missing result is *not* proof that GitHub did not accept a POST.
        rows = self._request(ISSUE_URL + "?state=all&per_page=100&sort=created&direction=desc", token)
        if not isinstance(rows, list):
            return None
        found = [_confirmed(obj, ref) for obj in rows]
        confirmed = [n for n in found if n is not None]
        return confirmed[0] if len(confirmed) == 1 else None


class ReportCoordinator:
    def __init__(self, db, github, clock=None, resolve_permalink=None, public_verifier=None):
        self.db = db
        self.github = github
        self.clock = clock or (lambda: datetime.now(timezone.utc))
        self.resolve_permalink = resolve_permalink or (lambda _marker_id: None)
        self.public_verifier = public_verifier or verify_public_regular

    @staticmethod
    def _outbox(marker, actor):
        return "pointifyReportDelivery", _digest("report-v1", marker, actor)

    def _authority(self, tx, actor, auth_time, marker):
        from firestore_server import Timestamp
        from regular_firestore_contract import _canonical_instant

        if (type(actor) is not str or IDENTIFIER.fullmatch(actor) is None or type(marker) is not str
                or MARKER.fullmatch(marker) is None or type(auth_time) is not int or not 0 < auth_time < 10**12):
            raise ReportRejected()
        row, config = self.db.read(tx, ("designs", marker), ("config", "community"), require_complete=True)
        if (config is None or any(config.fields.get(k) is not True
                for k in ("enabled", "publicReadEnabled", "writesEnabled")) or row is None):
            raise ReportRejected()
        d = row.fields
        if d.get("status") != "published" or type(d.get("version")) is not int or d["version"] != 1 or d.get("hasImage") is not False:
            raise ReportRejected()
        owner, slot = d.get("ownerUid"), d.get("slot")
        if (type(owner) is not str or not IDENTIFIER.fullmatch(owner) or owner == actor or type(slot) is not str
                or slot not in tuple(str(i) for i in range(1, 11)) or marker != owner + "_" + slot):
            raise ReportRejected()
        actor_birth, owner_birth = _account_birth(self.db, tx, actor), _account_birth(self.db, tx, owner)
        if actor_birth > auth_time * 1000:
            raise ReportRejected()
        created, published = d.get("createdAt"), d.get("publishedAt")
        if type(created) is not Timestamp or type(published) is not Timestamp:
            raise ReportRejected()
        owner_born = (owner_birth // 1000, (owner_birth % 1000) * 1_000_000)
        if (not owner_born <= _canonical_instant(created.value) <= _canonical_instant(published.value)
                <= _canonical_instant(row.version)):
            raise ReportRejected()
        self.public_verifier(self.db, tx, marker, row)
        return ["report-authority-v1", actor_birth, owner_birth, *_canonical_instant(created.value),
                *_canonical_instant(published.value), *_canonical_instant(row.version)]

    @staticmethod
    def _matches(fields, authority, marker, reason=None):
        saved = fields.get("authority")
        return (type(saved) is list and len(saved) == len(authority)
                and all(type(a) is type(b) and a == b for a, b in zip(saved, authority))
                and fields.get("markerId") == marker
                and (reason is None or fields.get("reason") == reason))

    def prepare(self, actor, auth_time, marker, reason):
        if (type(reason) is not str or reason not in REASONS or type(actor) is not str
                or IDENTIFIER.fullmatch(actor) is None or type(marker) is not str or MARKER.fullmatch(marker) is None):
            raise ReportRejected()
        path = ("designs", marker)
        report = path + ("reports", actor)
        box = self._outbox(marker, actor)
        quota = ("pointifyReportQuota", _digest("quota-v1", actor))
        day = self.clock().date().isoformat()
        ref = token_hex(16)

        def txn(tx):
            existing, delivery, limit = self.db.read(tx, report, box, quota, require_complete=True)
            count = limit.fields.get("count", 0) if limit is not None and limit.fields.get("day") == day else 0
            if delivery is None and (type(count) is not int or not 0 <= count < MAX_DAY):
                raise ReportRejected()
            authority = self._authority(tx, actor, auth_time, marker)
            # Check existing canonical record and reject changing its accepted reason.
            if existing is not None:
                if existing.fields.get("actorUid") != actor or existing.fields.get("reason") != reason or existing.fields.get("details") != "":
                    raise ReportRejected()
            if delivery is not None:
                fields = delivery.fields
                if existing is None or not self._matches(fields, authority, marker, reason) or not REFERENCE.fullmatch(fields.get("ref", "")) or fields.get("state") not in ("ready", "sending", "delivered"):
                    raise ReportRejected()
                return fields, []
            # Existing legacy reports cannot prove which incarnation they covered.
            # Preserve the original record; never create a replacement or second issue.
            if existing is not None:
                raise ReportRejected()
            # One notification per canonical marker/reporter pair. Rate admission
            # is in the same Firestore transaction; no issue before commit.
            delivery_fields = {"ref": ref, "reason": reason, "markerId": marker, "state": "ready", "nextCheckAt": 0, "authority": authority}
            writes = []
            if existing is None:
                write = self.db.write(report, {"actorUid": actor, "reason": reason, "details": ""}, exists=False)
                write["updateTransforms"] = [{"fieldPath": "createdAt", "setToServerValue": "REQUEST_TIME"}]
                writes.append(write)
            writes.extend((self.db.write(box, delivery_fields, exists=False),
                           self.db.write(quota, {"day": day, "count": count + 1},
                               exists=False if limit is None else None, version=None if limit is None else limit.version)))
            return delivery_fields, writes

        return self.db.transact(txn)

    def transition(self, actor, marker, ref, previous, new, number=None, claim=False, auth_time=None):
        path = self._outbox(marker, actor)

        def txn(tx):
            row, report = self.db.read(tx, path, ("designs", marker, "reports", actor), require_complete=True)
            if row is None or report is None or row.fields.get("ref") != ref or row.fields.get("state") != previous:
                return False, []
            authority = self._authority(tx, actor, auth_time, marker)
            if (not self._matches(row.fields, authority, marker, report.fields.get("reason"))
                    or report.fields.get("actorUid") != actor or report.fields.get("reason") not in REASONS
                    or report.fields.get("details") != ""):
                raise ReportRejected()
            fields = dict(row.fields, state=new)
            if claim:
                now = int(self.clock().timestamp())
                when = row.fields.get("nextCheckAt", 0)
                if type(when) is not int or when > now:
                    return False, []
                fields["nextCheckAt"] = now + 60
            if new == "delivered":
                fields["issueNumber"] = number
            return True, [self.db.write(path, fields, version=row.version)]

        return self.db.transact(txn)

    def assert_current(self, actor, auth_time, marker, ref, reason):
        def txn(tx):
            row, report = self.db.read(tx, self._outbox(marker, actor),
                    ("designs", marker, "reports", actor), require_complete=True)
            authority = self._authority(tx, actor, auth_time, marker)
            if (row is None or report is None or row.fields.get("ref") != ref
                    or row.fields.get("state") != "sending" or not self._matches(row.fields, authority, marker, reason)
                    or report.fields.get("actorUid") != actor or report.fields.get("reason") != reason
                    or report.fields.get("details") != ""):
                raise ReportRejected()
            return True, []
        return self.db.transact(txn)

    def submit(self, actor, auth_time, marker, reason):
        record = self.prepare(actor, auth_time, marker, reason)
        state, ref = record["state"], record["ref"]
        if state == "delivered":
            return "delivered"
        if state == "sending":
            if not self.transition(actor, marker, ref, "sending", "sending", claim=True, auth_time=auth_time):
                return "pending"
            # Unknown results never automatically reissue a POST. A later
            # explicit report confirmation may reconcile an already-created issue.
            try:
                token = self.github.token()
                self.assert_current(actor, auth_time, marker, ref, reason)
                number = self.github.reconcile(token, ref)
                if number and self.transition(actor, marker, ref, "sending", "delivered", number, auth_time=auth_time):
                    return "delivered"
            except Exception:
                pass
            return "pending"
        if not self.transition(actor, marker, ref, "ready", "sending", claim=True, auth_time=auth_time):
            return "pending"
        try:
            token = self.github.token()
        except Exception:
            # No issue request was sent, so a later explicit retry is safe.
            self.transition(actor, marker, ref, "sending", "ready", auth_time=auth_time)
            return "pending"
        try:
            permalink = self.resolve_permalink(marker)
            try:
                issue_body(ref, reason, permalink)
            except ReportRejected:
                permalink = None
            # This final Firestore check cannot be atomic with the external GitHub POST.
            self.assert_current(actor, auth_time, marker, ref, reason)
            number = self.github.create(token, ref, reason, permalink)
            if number and self.transition(actor, marker, ref, "sending", "delivered", number, auth_time=auth_time):
                return "delivered"
        except Exception:
            pass
        return "pending"


def make_report_wsgi(coordinator, verify_claims):
    def response(start, status, result):
        wire = json.dumps({"status": result}, separators=(",", ":")).encode()
        start(status, [("Content-Type", "application/json"), ("Content-Length", str(len(wire))),
                       ("Cache-Control", "no-store"), ("X-Content-Type-Options", "nosniff")])
        return [wire]

    def app(env, start):
        if env.get("PATH_INFO") != PATH or env.get("REQUEST_METHOD") != "POST":
            return response(start, "404 Not Found", "not_found")
        bearer = env.get("HTTP_AUTHORIZATION", "")
        if type(bearer) is not str or not bearer.startswith("Bearer ") or not 20 <= len(bearer) <= 8_192:
            return response(start, "401 Unauthorized", "unauthorized")
        try:
            claims = verify_claims(bearer[7:])
            actor = claims.get("sub")
            auth_time = claims.get("auth_time")
            if (claims.get("email_verified") is not True or type(actor) is not str or not IDENTIFIER.fullmatch(actor)
                    or type(auth_time) is not int or not 0 < auth_time <= int(time())):
                raise ReportRejected()
        except Exception:
            return response(start, "401 Unauthorized", "unauthorized")
        try:
            raw_len = env.get("CONTENT_LENGTH", "")
            if not re.fullmatch(r"[1-9][0-9]{0,2}", raw_len) or int(raw_len) > 512 or env.get("HTTP_TRANSFER_ENCODING") or env.get("HTTP_CONTENT_ENCODING") or env.get("CONTENT_TYPE") != "application/json":
                raise ReportRejected()
            wire = env["wsgi.input"].read(int(raw_len))
            if len(wire) != int(raw_len):
                raise ReportRejected()
            body = json.loads(wire)
            if type(body) is not dict or set(body) != {"markerId", "reason"}:
                raise ReportRejected()
            result = coordinator.submit(actor, auth_time, body["markerId"], body["reason"])
        except (ReportRejected, ValueError, TypeError, KeyError):
            return response(start, "400 Bad Request", "rejected")
        except Exception:
            return response(start, "503 Service Unavailable", "unknown")
        return response(start, "200 OK" if result == "delivered" else "202 Accepted", result)

    return app
