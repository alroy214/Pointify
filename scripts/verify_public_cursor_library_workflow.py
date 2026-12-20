"""Dedicated workflow's exact read-only Render library client."""
from hashlib import sha256
import json
import os
from time import monotonic
from urllib.request import ProxyHandler, Request, build_opener

from library_release_assets import MAX_TOTAL, Unavailable
from prepare_regular_gallery_workflow import REF, REPO, REPO_ID, _mint_job_token
from read_public_cursor_library import (
    MAX_MANIFEST_BYTES, ORIGIN, CatalogReply, ManifestReply, _catalog, _metadata,
)
from regular_render_gallery_preflight import _NoRedirect, _TOKEN, _pairs

AUDIENCE = "urn:pointify:render:preview:gallery-library:v1"
WORKFLOW_REF = REPO + "/.github/workflows/community-cursor-library.yml@" + REF
_ROOT = ORIGIN + "/api/expert/v2/gallery/"
_MANIFEST, _BUNDLE = (_ROOT + "library-" + suffix for suffix in ("manifest", "bundle"))
_MAGIC = b"POINTIFY-LIBRARY/1\n"
_PREFIX_BYTES = len(_MAGIC) + 8
_MAX_BUNDLE = _PREFIX_BYTES + 2 * MAX_MANIFEST_BYTES + MAX_TOTAL
_CHUNK = 65_536
_VERIFY_SECONDS = 150
_SOCKET_SECONDS = 55
_EXPECTED = {
    "GITHUB_REPOSITORY": REPO, "GITHUB_REPOSITORY_ID": REPO_ID, "GITHUB_REF": REF,
    "GITHUB_WORKFLOW_REF": WORKFLOW_REF, "GITHUB_EVENT_NAME": "workflow_dispatch",
    "RUNNER_ENVIRONMENT": "github-hosted",
}


def _checked_get(endpoint, token, *, bound, deadline, consume):
    if endpoint not in (_MANIFEST, _BUNDLE):
        raise Unavailable()
    content = "application/octet-stream" if endpoint == _BUNDLE else "application/json"
    if type(token) is not str or not 1 <= len(token) <= 8192 or not _TOKEN.fullmatch(token):
        raise Unavailable()
    remaining = deadline - monotonic()
    if remaining <= 0:
        raise Unavailable()
    req = Request(endpoint, method="GET", headers={
        "Authorization": "Bearer " + token, "Accept": content, "Cache-Control": "no-store",
    })
    with build_opener(ProxyHandler({}), _NoRedirect()).open(req, timeout=min(remaining, _SOCKET_SECONDS)) as reply:
        length = reply.headers.get("Content-Length")
        if (reply.status != 200 or reply.geturl() != endpoint
                or reply.headers.get_content_type() != content or reply.headers.get("Content-Encoding")
                or type(length) is not str or not length.isascii() or not length.isdecimal()
                or len(length) > 8 or not 1 <= int(length) <= bound):
            raise Unavailable()

        def read(size):
            if monotonic() >= deadline:
                raise Unavailable()
            data = reply.read1(size)
            if monotonic() >= deadline or type(data) is not bytes or len(data) > size:
                raise Unavailable()
            return data

        result = consume(read, int(length))
        if read(1):
            raise Unavailable()
        return result


def _take(read, length):
    result = bytearray()
    while len(result) < length:
        part = read(min(_CHUNK, length - len(result)))
        if not part:
            raise Unavailable()
        result.extend(part)
    return bytes(result)


def _section(read):
    length = int.from_bytes(_take(read, 4), "big")
    if not 1 <= length <= MAX_MANIFEST_BYTES:
        raise Unavailable()
    return _take(read, length)


def _bundle(read, advertised):
    if _take(read, len(_MAGIC)) != _MAGIC:
        raise Unavailable()
    raw_manifest = _section(read)
    revision, expected = _metadata(ManifestReply(ORIGIN, raw_manifest))
    raw_catalog = _section(read)
    value = json.loads(raw_catalog, object_pairs_hook=_pairs)
    if (type(value) is not dict or value.keys() != {"schema", "revision", "regular", "expert"}
            or type(value["schema"]) is not int or value["schema"] != 1 or value["revision"] != revision):
        raise Unavailable()
    regular, expert = _catalog(CatalogReply(ORIGIN, value["regular"], value["expert"]), revision, expected)
    if advertised != _PREFIX_BYTES + len(raw_manifest) + len(raw_catalog) + sum(n for n, _ in expected.values()):
        raise Unavailable()
    for length, wanted in expected.values():
        digest = sha256()
        remaining = length
        while remaining:
            data = read(min(_CHUNK, remaining))
            if not data:
                raise Unavailable()
            digest.update(data)
            remaining -= len(data)
        if digest.hexdigest() != wanted:
            raise Unavailable()
    return raw_manifest, (len(regular["rows"]), len(expert["rows"]), len(expected))


def verify_from_workflow(env):
    if any(env.get(key) != value for key, value in _EXPECTED.items()):
        raise Unavailable()
    deadline = monotonic() + _VERIFY_SECONDS
    try:
        token = _mint_job_token(env, AUDIENCE)
        manifest, counts = _checked_get(_BUNDLE, token, bound=_MAX_BUNDLE, deadline=deadline, consume=_bundle)
        fresh = _checked_get(_MANIFEST, token, bound=MAX_MANIFEST_BYTES, deadline=deadline, consume=_take)
        if manifest != fresh:
            raise Unavailable()
        return counts
    except Exception:
        raise Unavailable() from None


def main(env):
    try:
        regular, expert, files = verify_from_workflow(env)
    except Unavailable:
        raise SystemExit("Complete cursor-library proof unavailable. No publication or artifact was written.") from None
    print(f"Verified complete cursor-library snapshot: {regular} Regular, {expert} Expert, {files} files. No writes.")


if __name__ == "__main__":
    main(os.environ)
