"""Asset-only boundary for the dedicated public-library prerelease, not the README top three."""
from hashlib import sha256
import json
import re
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

REPO = "alroy214/Pointify"
TAG = "community-cursor-library"
LIBRARY_RELEASE = "https://github.com/" + REPO + "/releases/download/" + TAG + "/"
API = "https://api.github.com/repos/" + REPO
UPLOAD = "https://uploads.github.com/repos/" + REPO
NAME = re.compile(r"cursor-[a-f0-9]{64}\.(?:png|pointify)")
HEX = re.compile(r"[a-f0-9]{64}")
STEM = re.compile(r"cursor-[a-f0-9]{64}")
REVISION_MAX = 512
LIMIT = 2_000_000
MAX_PAGES = 20
MAX_TOTAL = 64_000_000
MAX_UPLOADS = 8


class Unavailable(Exception):
    """No independently confirmed complete asset manifest."""


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def _pairs(rows):
    result = {}
    for key, value in rows:
        if key in result:
            raise Unavailable()
        result[key] = value
    return result


_LEGACY_JOB_TOKEN = re.compile(r"[A-Za-z0-9_-]{1,1024}")
_STATELESS_JOB_TOKEN = re.compile(r"ghs_[0-9]{1,30}_[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+")


def valid_github_job_bearer(token):
    """Validate the safe wire envelope only; GitHub authenticates the bearer.

    Installation tokens are opaque. Support GitHub's legacy form and bounded
    stateless form without decoding or logging either credential.
    """
    return (type(token) is str and 1 <= len(token) <= 8192
            and (_LEGACY_JOB_TOKEN.fullmatch(token) is not None
                 or _STATELESS_JOB_TOKEN.fullmatch(token) is not None))


class LibraryRelease:
    def __init__(self, token):
        if not valid_github_job_bearer(token):
            raise Unavailable()
        self._token = token
        self._http = build_opener(ProxyHandler({}), NoRedirect())

    def _call(self, method, url, data=None, content_type="application/json"):
        try:
            req = Request(url, data=data, method=method, headers={
                "Authorization": "Bearer " + self._token, "Accept": "application/vnd.github+json",
                "X-GitHub-Api-Version": "2022-11-28", "Content-Type": content_type,
            })
            with self._http.open(req, timeout=12) as response:
                if (response.geturl() != url or response.status != (201 if method == "POST" else 200)
                        or response.headers.get_content_type() != "application/json"
                        or response.headers.get("Content-Encoding")):
                    raise Unavailable()
                raw = response.read(LIMIT + 1)
                link = response.headers.get("Link")
            if not 0 < len(raw) <= LIMIT or (link is not None and len(link) > 4096):
                raise Unavailable()
            return json.loads(raw, object_pairs_hook=_pairs), link
        except Exception:
            raise Unavailable() from None

    def release_id(self):
        row, _ = self._call("GET", API + "/releases/tags/" + TAG)
        if (type(row) is not dict or row.get("tag_name") != TAG or row.get("draft") is not False
                or row.get("prerelease") is not True or type(row.get("id")) is not int or row["id"] <= 0):
            raise Unavailable()
        return row["id"]

    def list_assets(self, release):
        _check_id(release)
        records, ids = {}, set()
        for page in range(1, MAX_PAGES + 1):
            url = API + f"/releases/{release}/assets?per_page=100&page={page}"
            rows, link = self._call("GET", url)
            if type(rows) is not list or len(rows) > 100:
                raise Unavailable()
            # The fixed endpoint is never allowed to point at another host or release.
            next_page = _has_next(link, release, page)
            for row in rows:
                row = self._listing_row(row)
                name, number, _, _ = _asset(row)
                if name in records or number in ids:
                    raise Unavailable()
                records[name] = row
                ids.add(number)
            if len(rows) < 100:
                if next_page:
                    raise Unavailable()
                return records
            # Even without a next link, a full page needs an additional terminal page.
        raise Unavailable()

    def _listing_row(self, row):
        return row

    def upload_asset(self, release, name, payload):
        _check_id(release)
        if (type(name) is not str or not NAME.fullmatch(name)
                or type(payload) is not bytes or not 0 < len(payload) <= LIMIT):
            raise Unavailable()
        url = UPLOAD + f"/releases/{release}/assets?" + urlencode({"name": name})
        media_type = "image/png" if name.endswith(".png") else "application/octet-stream"
        row, _ = self._call("POST", url, payload, media_type)
        return row


def _check_id(number):
    if type(number) is not int or not 0 < number < 2**63:
        raise Unavailable()


def _has_next(link, release, page):
    if link is None:
        return False
    relations = set()
    for value in link.split(","):
        match = re.fullmatch(r'\s*<([^>]+)>;\s*rel="(next|last|first|prev)"\s*', value)
        if not match:
            raise Unavailable()
        url, relation = match.groups()
        prefixes = (API + f"/releases/{release}/assets?",
                    f"https://api.github.com/repositories/1485379041/releases/{release}/assets?")
        prefix = next((candidate for candidate in prefixes if url.startswith(candidate)), None)
        if prefix is None:
            raise Unavailable()
        params = url[len(prefix):]
        order = re.fullmatch(r"(?:per_page=100&page=([1-9][0-9]{0,4})|page=([1-9][0-9]{0,4})&per_page=100)", params)
        if order is None or relation in relations:
            raise Unavailable()
        target = int(order[1] or order[2])
        if (relation == "next" and target != page + 1 or relation == "prev" and target != page - 1
                or relation == "first" and target != 1 or relation == "last" and target < page):
            raise Unavailable()
        relations.add(relation)
    return "next" in relations


def _asset(row):
    if type(row) is not dict:
        raise Unavailable()
    name, number, size, digest = (row.get(k) for k in ("name", "id", "size", "digest"))
    _check_id(number)
    if (type(name) is not str or not NAME.fullmatch(name)
            or row.get("browser_download_url") != LIBRARY_RELEASE + name or row.get("state") != "uploaded"
            or type(size) is not int or not 0 < size <= LIMIT
            or type(digest) is not str or not digest.startswith("sha256:") or not HEX.fullmatch(digest[7:])):
        raise Unavailable()
    return name, number, size, digest[7:]


def _manifest(read):
    regular, expert, assets = read()
    expected = {}
    seen = set()
    revisions = []
    for kind, snapshot in (("vector", regular), ("expert", expert)):
        if (type(snapshot) is not dict or set(snapshot) != {"revision", "complete", "rows"}
                or snapshot["complete"] is not True or type(snapshot["revision"]) is not str
                or not 1 <= len(snapshot["revision"]) <= REVISION_MAX or type(snapshot["rows"]) is not list
                or len(snapshot["rows"]) >= MAX_PAGES * 50):
            raise Unavailable()
        revisions.append(snapshot["revision"])
        for row in snapshot["rows"]:
            if (type(row) is not dict or set(row) != {"row", "pngDigest", "profileDigest"}
                    or type(row["row"]) is not dict):
                raise Unavailable()
            stem = row["row"].get("stem")
            if (row["row"].get("kind") != kind or type(stem) is not str or not STEM.fullmatch(stem)
                    or stem in seen):
                raise Unavailable()
            seen.add(stem)
            for suffix, digest in (("png", row["pngDigest"]), ("pointify", row["profileDigest"])):
                if type(digest) is not str or not HEX.fullmatch(digest):
                    raise Unavailable()
                expected[f"{stem}.{suffix}"] = digest
    if (revisions[0] != revisions[1] or len(expected) >= MAX_PAGES * 100
            or type(assets) is not dict or assets.keys() != expected.keys()):
        raise Unavailable()
    total = 0
    for name, data in assets.items():
        if type(data) is not bytes or not 0 < len(data) <= LIMIT:
            raise Unavailable()
        total += len(data)
        if total > MAX_TOTAL or sha256(data).hexdigest() != expected[name]:
            raise Unavailable()
    # Detach from provider-owned mutable mappings.
    return revisions[0], dict(expected), dict(assets)


def _matches(row, name, expected, assets):
    confirmed_name, _, size, digest = _asset(row)
    return confirmed_name == name and size == len(assets[name]) and digest == expected[name]


def confirm_library_assets(client, trusted_snapshot, *, upload=False):
    """Return only independent digest confirmations for the whole current manifest.

    trusted_snapshot is an in-process authoritative exhaustive scan, NOT JSON, a dispatch
    payload or a local cache. It must return (regular, expert, canonical asset bytes).
    Upload is explicitly opt-in; this helper never creates or deletes a release or an
    asset. Conflicts fail closed. Successful remote uploads cannot be rolled back
    atomically; no Markdown publication follows a partial failure.
    """
    if type(upload) is not bool or not callable(trusted_snapshot):
        raise Unavailable()
    initial = _manifest(trusted_snapshot)
    _, expected, assets = initial
    release = client.release_id()
    present = client.list_assets(release)
    if any(not _matches(present[name], name, expected, assets) for name in expected if name in present):
        raise Unavailable()
    missing = sorted(expected.keys() - present.keys())
    if missing and (not upload or len(missing) > MAX_UPLOADS):
        raise Unavailable()
    for name in missing:
        if client.release_id() != release or _manifest(trusted_snapshot) != initial:
            raise Unavailable()
        reply = client.upload_asset(release, name, assets[name])
        if not _matches(reply, name, expected, assets):
            raise Unavailable()
    if client.release_id() != release:
        raise Unavailable()
    confirmed = client.list_assets(release)
    if (any(name not in confirmed or not _matches(confirmed[name], name, expected, assets) for name in expected)
            or _manifest(trusted_snapshot) != initial):
        raise Unavailable()
    return {name: _asset(confirmed[name])[3] for name in expected}
