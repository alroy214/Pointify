"""Pinned private Reports App HTTP transport; no activation or secret reader."""
import json
import re
from time import time
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

from report_notification_contract import (
    DeliveryState, NOTIFICATION_ID, PrivateModerationScope, installation_request,
    issue_payload, valid_created_issue, valid_installation_scope,
)

API = "https://api.github.com"
VERSION = "2026-03-10"
TOKEN = re.compile(r"ghs_[A-Za-z0-9_.-]{16,4092}")
JWT = re.compile(r"[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+")
MAX_LIST_PAGES = 3
MAX_JSON = 262144


def _unique_json(pairs):
    result = {}
    for name, value in pairs:
        if name in result:
            raise ValueError("duplicate JSON key")
        result[name] = value
    return result


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class PrivateReportTransport:
    def __init__(self, app_id, scope, load_key, *, opener=None, signer=None, clock=time):
        if type(app_id) is not int or app_id <= 0 or type(scope) is not PrivateModerationScope:
            raise ValueError("trusted Reports App configuration required")
        if not callable(load_key):
            raise ValueError("protected Reports key supplier required")
        self._app_id = app_id
        self._scope = scope
        self._load_key = load_key
        self._open = opener or build_opener(ProxyHandler({}), _NoRedirect()).open
        self._signer = signer
        self._clock = clock

    def _json(self, url, bearer, method, data=None, *, cap=MAX_JSON):
        # Only callers below construct URL from exact pinned configuration.
        body = None if data is None else json.dumps(data, separators=(",", ":")).encode("ascii")
        headers = {"Authorization": "Bearer " + bearer, "Accept": "application/vnd.github+json",
                   "X-GitHub-Api-Version": VERSION, "Accept-Encoding": "identity",
                   "User-Agent": "Pointify-Preview-Reports"}
        if data is not None:
            headers["Content-Type"] = "application/json"
        request = Request(url, data=body, method=method, headers=headers)
        with self._open(request, timeout=5) as response:
            if (response.status != (201 if method == "POST" else 200)
                    or response.geturl() != url
                    or response.headers.get("Content-Encoding", "identity").lower() != "identity"
                    or response.headers.get("Content-Type", "").split(";", 1)[0].strip().lower() != "application/json"):
                raise ValueError("unexpected private transport response")
            raw = response.read(cap + 1)
            if not 0 < len(raw) <= cap:
                raise ValueError("bounded private response required")
            return json.loads(raw, object_pairs_hook=_unique_json), response.headers.get("Link", "")

    def acquire_token(self, installation_id, request_data):
        scope = self._scope
        if installation_id != scope.installation_id or request_data != installation_request(scope):
            raise ValueError("installation scope mismatch")
        key = self._load_key()
        if type(key) is not bytes or not 1 <= len(key) <= 8192:
            raise ValueError("bounded Reports key required")
        if self._signer is None:
            import jwt
            sign = jwt.encode
        else:
            sign = self._signer
        now = int(self._clock())
        assertion = sign({"iss": str(self._app_id), "iat": now-30, "exp": now+300}, key, algorithm="RS256")
        if type(assertion) is not str or not JWT.fullmatch(assertion) or len(assertion) > 8192:
            raise ValueError("invalid App assertion")
        url = f"{API}/app/installations/{scope.installation_id}/access_tokens"
        result, _ = self._json(url, assertion, "POST", request_data, cap=65536)
        if (not valid_installation_scope(result, scope) or type(result.get("token")) is not str
                or not TOKEN.fullmatch(result["token"])):
            raise ValueError("private token scope unverified")
        return result

    def _require_token(self, token):
        if type(token) is not str or not TOKEN.fullmatch(token):
            raise ValueError("installation token syntax")

    def post_issue(self, url, token, payload):
        self._require_token(token)
        if url != self._scope.issues_url or type(payload) is not dict:
            raise ValueError("issue scope mismatch")
        body = payload.get("body")
        match = re.search(r"Notification reference: `([0-9a-f]{32})`$", body) if type(body) is str else None
        if not match or payload != issue_payload(self._scope, match.group(1), DeliveryState.RESERVED):
            raise ValueError("noncanonical private payload")
        # Exactly one POST. Caller is responsible for durable reservation and ambiguity.
        result, _ = self._json(url, token, "POST", payload)
        return result

    def read_issue(self, url, token):
        self._require_token(token)
        base = self._scope.issues_url + "/"
        if type(url) is not str or not url.startswith(base) or not re.fullmatch(r"[1-9][0-9]{0,10}", url[len(base):]):
            raise ValueError("issue read scope mismatch")
        return self._json(url, token, "GET")[0]

    def reconcile_issue(self, url, token, reference):
        self._require_token(token)
        if url != self._scope.issues_url or type(reference) is not str or not NOTIFICATION_ID.fullmatch(reference):
            raise ValueError("reconcile scope mismatch")
        matches = []
        expected = issue_payload(self._scope, reference, DeliveryState.RESERVED)
        # Never trust or follow arbitrary Link URLs; pages are fixed and bounded.
        for page in range(1, MAX_LIST_PAGES+1):
            result, links = self._json(f"{url}?state=all&per_page=100&page={page}", token, "GET")
            if type(result) is not list or len(result) > 100 or any(type(x) is not dict for x in result):
                return {"complete": False, "matches": []}
            for item in result:
                if item.get("body") == expected["body"]:
                    if "pull_request" in item or not valid_created_issue(item, self._scope, reference):
                        return {"complete": False, "matches": []}
                    matches.append(item)
            if not links or 'rel="next"' not in links:
                # A full result with no visible next relation is still ambiguous.
                return {"complete": len(result) < 100, "matches": matches}
        return {"complete": False, "matches": matches}
