"""Anonymous read-only Firebase gallery candidate. No Render, credentials or media."""
import datetime
import json
import re
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, Request, build_opener

ROOT = ("https://firestore.googleapis.com/v1/projects/pointify-community-preview/"
        "databases/(default)/documents/")
ID = re.compile(r"[0-9a-f]{64}")
TIME = re.compile(r"(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(\d{1,9}))?Z")

class Unavailable(Exception):
    def __init__(self, reason="invalid-response"):
        super().__init__(reason)
        self.reason = reason

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

def request(path, optional=False):
    req = Request(ROOT + path, headers={"Accept": "application/json", "Cache-Control": "no-cache"})
    try:
        with build_opener(NoRedirect()).open(req, timeout=4) as reply:
            raw = reply.read(8193)
            if len(raw) > 8192 or reply.headers.get_content_type() != "application/json":
                raise Unavailable()
            fields = json.loads(raw).get("fields")
            if type(fields) is not dict:
                raise Unavailable()
            return fields
    except HTTPError as error:
        if optional and error.code in (403, 404):
            return None  # A particular entry may have been hidden, erased, or replaced.
        reason = {403: "permission-denied", 404: "index-not-found"}.get(error.code, "upstream-unavailable")
        raise Unavailable(reason) from None
    except OSError:
        raise Unavailable("upstream-unavailable") from None
    except (ValueError, AttributeError):
        raise Unavailable() from None

def timestamp(value):
    match = TIME.fullmatch(value) if isinstance(value, str) else None
    if not match:
        raise Unavailable()
    seconds, fraction = match.groups()
    datetime.datetime.strptime(seconds, "%Y-%m-%dT%H:%M:%S")
    return seconds, (fraction or "").ljust(9, "0")

def latest(read=request):
    try:
        index = read("communityGalleryCandidates/latest")
        if set(index) != {"schema", "ids"} or index["schema"] != {"integerValue": "1"}:
            raise Unavailable()
        encoded = index["ids"]["arrayValue"].get("values", [])
        if type(encoded) is not list or len(encoded) > 24:
            raise Unavailable()
        ids = [field["stringValue"] for field in encoded]
        if len(set(ids)) != len(ids) or any(type(i) is not str or not ID.fullmatch(i) for i in ids):
            raise Unavailable()
        rows = []
        for uid in ids:
            fields = read("communityGalleryEntries/" + uid, optional=True)
            if fields is None:
                continue
            if set(fields) != {"kind", "publishedAt"}:
                raise Unavailable()
            kind = fields["kind"]["stringValue"]
            if kind not in ("vector", "expert"):
                raise Unavailable()
            rows.append((timestamp(fields["publishedAt"]["timestampValue"]), kind, uid))
        # Refuse to publish a synthetic “empty” result when the index existed
        # but all reads suddenly hit a global access restriction.
        if ids and not rows:
            raise Unavailable("no-verifiable-entries")
        rows.sort(reverse=True)
        return [{"kind": kind, "id": uid} for _, kind, uid in rows[:3]]
    except (KeyError, TypeError, ValueError, AttributeError):
        raise Unavailable() from None

if __name__ == "__main__":
    try:
        print(f"Verified gallery entries: {len(latest())}")
    except Unavailable as error:
        raise SystemExit(f"Direct Firebase gallery unavailable ({error.reason}); no links published.") from None
