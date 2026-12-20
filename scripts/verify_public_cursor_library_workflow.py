"""Dedicated workflow's exact read-only Render library client."""
import json
import os
from time import monotonic
from urllib.request import ProxyHandler, Request, build_opener

from library_release_assets import HEX, LIMIT, NAME, Unavailable
from prepare_regular_gallery_workflow import REF, REPO, REPO_ID, _mint_job_token
from read_public_cursor_library import (
    MAX_MANIFEST_BYTES, ORIGIN, CatalogReply, FileReply, ManifestReply, read_verified_library_snapshot,
)
from regular_render_gallery_preflight import _NoRedirect, _TOKEN, _pairs

AUDIENCE = "urn:pointify:render:preview:gallery-library:v1"
WORKFLOW_REF = REPO + "/.github/workflows/community-cursor-library.yml@" + REF
_ROOT = ORIGIN + "/api/expert/v2/gallery/"
_MANIFEST, _CATALOG, _ASSET = (_ROOT + "library-" + suffix for suffix in ("manifest", "catalog", "asset"))
_EXPECTED = {
    "GITHUB_REPOSITORY": REPO, "GITHUB_REPOSITORY_ID": REPO_ID, "GITHUB_REF": REF,
    "GITHUB_WORKFLOW_REF": WORKFLOW_REF, "GITHUB_EVENT_NAME": "workflow_dispatch",
    "RUNNER_ENVIRONMENT": "github-hosted",
}


def _hex(value):
    return type(value) is str and HEX.fullmatch(value) is not None


def _fetch(endpoint, sealed_token, *, max_bytes, timeout, payload=None, binary=False):
    try:
        expected = {
            _MANIFEST: ("GET", False), _CATALOG: ("POST", False), _ASSET: ("POST", True),
        }
        method = "GET" if payload is None else "POST"
        bound = LIMIT if binary else MAX_MANIFEST_BYTES
        if (expected.get(endpoint) != (method, binary) or type(max_bytes) is not int
                or not 1 <= max_bytes <= bound or type(timeout) not in (int, float) or not 0 < timeout <= 45):
            raise Unavailable()
        token = sealed_token()
        if type(token) is not str or not 1 <= len(token) <= 8192 or not _TOKEN.fullmatch(token):
            raise Unavailable()
        content = "application/octet-stream" if binary else "application/json"
        headers = {"Authorization": "Bearer " + token, "Accept": content, "Cache-Control": "no-store"}
        body = None
        if payload is not None:
            body = json.dumps(payload, separators=(",", ":"), sort_keys=True).encode("ascii")
            if len(body) > 512:
                raise Unavailable()
            headers["Content-Type"] = "application/json"
        req = Request(endpoint, method=method, data=body, headers=headers)
        deadline = monotonic() + timeout
        with build_opener(ProxyHandler({}), _NoRedirect()).open(req, timeout=min(timeout, 10)) as response:
            length = response.headers.get("Content-Length")
            if (response.status != 200 or response.geturl() != endpoint
                    or response.headers.get_content_type() != content or response.headers.get("Content-Encoding")
                    or (length is not None and (not length.isascii() or not length.isdecimal() or len(length) > 7
                                                or not 1 <= int(length) <= max_bytes))
                    or (binary and (length is None or int(length) != max_bytes))):
                raise Unavailable()
            result = bytearray()
            while len(result) <= max_bytes:
                if monotonic() >= deadline:
                    raise Unavailable()
                part = response.read1(min(65_536, max_bytes + 1 - len(result)))
                if monotonic() >= deadline:
                    raise Unavailable()
                if not part:
                    break
                result.extend(part)
            if not 1 <= len(result) <= max_bytes or (length is not None and len(result) != int(length)):
                raise Unavailable()
            return bytes(result)
    except Exception:
        raise Unavailable() from None


def verify_from_workflow(env):
    if any(env.get(key) != value for key, value in _EXPECTED.items()):
        raise Unavailable()
    token = None

    def sealed_token():
        nonlocal token
        if token is None:
            token = _mint_job_token(env, AUDIENCE)
        return token

    def manifest(**budget):
        return ManifestReply(ORIGIN, _fetch(_MANIFEST, sealed_token, **budget))

    def catalog(revision, **budget):
        if not _hex(revision):
            raise Unavailable()
        raw = _fetch(_CATALOG, sealed_token, payload={"revision": revision}, **budget)
        value = json.loads(raw, object_pairs_hook=_pairs)
        if (type(value) is not dict or value.keys() != {"schema", "revision", "regular", "expert"}
                or type(value["schema"]) is not int or value["schema"] != 1 or value["revision"] != revision):
            raise Unavailable()
        return CatalogReply(ORIGIN, value["regular"], value["expert"])

    def asset(revision, name, *, sha256_digest, **budget):
        if not _hex(revision) or not _hex(sha256_digest) or type(name) is not str or NAME.fullmatch(name) is None:
            raise Unavailable()
        body = _fetch(_ASSET, sealed_token, payload={"revision": revision, "file": name, "sha256": sha256_digest},
                      binary=True, **budget)
        return FileReply(ORIGIN, revision, name, body)

    regular, expert, assets = read_verified_library_snapshot(read_manifest=manifest, read_catalog=catalog, read_file=asset)
    return len(regular["rows"]), len(expert["rows"]), len(assets)


def main(env):
    try:
        regular, expert, files = verify_from_workflow(env)
    except Unavailable:
        raise SystemExit("Complete cursor-library proof unavailable. No publication or artifact was written.") from None
    print(f"Verified complete cursor-library snapshot: {regular} Regular, {expert} Expert, {files} files. No writes.")


if __name__ == "__main__":
    main(os.environ)
