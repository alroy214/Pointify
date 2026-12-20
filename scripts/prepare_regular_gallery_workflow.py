"""Protected main's typed Regular review entry. No GitHub publishing or upload."""
import hashlib
import json
import os
from pathlib import Path
import re
import tempfile
from unicodedata import category, normalize
from urllib.parse import parse_qsl, quote, unquote_to_bytes, urlsplit, urlunsplit
from urllib.request import ProxyHandler, Request, build_opener

from firebase_gallery_catalog import Unavailable
from regular_render_gallery_preflight import prepare_regular_event as prepare_current_regular_gallery_event
from regular_render_gallery_preflight import AUDIENCE, _NoRedirect

REPO = "alroy214/Pointify"
REPO_ID = "1485379041"
REF = "refs/heads/main"
WORKFLOW_REF = REPO + "/.github/workflows/community-gallery-hourly.yml@" + REF
_SELECTOR = re.compile(r"[a-f0-9]{64}")
_TOKEN = re.compile(r"[A-Za-z0-9._~+/-]{1,8192}={0,2}")
_ACTIONS_HOST = re.compile(r"(?:[a-z0-9-]+\.)+actions\.githubusercontent\.com")
_ACTION_PATH_SEGMENT = re.compile(r"(?:[A-Za-z0-9._~!$&'()*+,;=:@-]|%[0-9A-Fa-f]{2})+")


class OidcReadUnavailable(Unavailable):
    """Only fixed internal stages, never runtime values or error strings."""

    _LABELS = frozenset({
        "job-scope", "oidc-endpoint-missing", "oidc-endpoint-rejected", "oidc-path-rejected", "oidc-query-rejected", "oidc-credential-missing",
        "oidc-credential-rejected", "oidc-transport", "oidc-response", "oidc-jwt-rejected",
        "render-authorization", "render-transport", "render-response", "snapshot-invalid",
        "snapshot-changed", "review-staging",
    })

    def __init__(self, stage):
        self.stage = stage if stage in self._LABELS else "review-staging"
        super().__init__()


def _approved(env):
    exact = {
        "GITHUB_REPOSITORY": REPO, "GITHUB_REPOSITORY_ID": REPO_ID,
        "GITHUB_REF": REF, "GITHUB_WORKFLOW_REF": WORKFLOW_REF,
        "GITHUB_EVENT_NAME": "workflow_dispatch", "RUNNER_ENVIRONMENT": "github-hosted",
        "GALLERY_KIND": "regular",
    }
    return all(env.get(field) == value for field, value in exact.items())


def _request_token(env, audience):
    if audience != AUDIENCE or not _approved(env):
        raise Unavailable()
    return _mint_job_token(env, audience)


def _action_path_is_safe(path):
    # Route is provider-issued and opaque. Validate its shape without rewriting encoded segments.
    if not path.startswith("/") or len(path) > 2048 or "//" in path:
        return False
    for segment in path[1:].removesuffix("/").split("/"):
        if not segment:  # The exact root is a valid route.
            continue
        if not _ACTION_PATH_SEGMENT.fullmatch(segment):
            return False
        try:
            decoded = unquote_to_bytes(segment).decode("utf-8", errors="strict")
        except UnicodeDecodeError:
            return False
        canonical = normalize("NFKC", decoded)
        # No double decoding, percent-encoded separators, query delimiters, or traversal.
        if canonical in (".", "..") or any(category(char).startswith("C") or char in "/\\%?#"
                                               for char in canonical):
            return False
    return True


def _mint_job_token(env, audience):
    # Callers must perform their own exact workflow and audience checks before minting.
    endpoint = env.get("ACTIONS_ID_TOKEN_REQUEST_URL")
    if not endpoint:
        raise OidcReadUnavailable("oidc-endpoint-missing")
    phase = "oidc-endpoint-rejected"
    try:
        # Reject raw characters urlsplit might otherwise silently strip.
        if any(ord(char) <= 32 or ord(char) == 127 or char == "\\" for char in endpoint):
            raise Unavailable()
        base = urlsplit(endpoint)
        if (len(endpoint) > 4096 or base.scheme != "https" or not _ACTIONS_HOST.fullmatch(base.hostname or "")
                or base.username is not None or base.password is not None or base.port not in (None, 443)
                or base.fragment):
            raise Unavailable()
        phase = "oidc-path-rejected"
        # GitHub supplies this path opaquely; no specific service route suffix is contractual.
        path = base.path or "/"  # HTTP origin-form uses "/" for an empty HTTPS path.
        if not _action_path_is_safe(path):
            raise Unavailable()
        phase = "oidc-query-rejected"
        if any(key == "audience" for key, _ in parse_qsl(base.query, max_num_fields=16)):
            raise Unavailable()
        credential = env.get("ACTIONS_ID_TOKEN_REQUEST_TOKEN")
        if not credential:
            raise OidcReadUnavailable("oidc-credential-missing")
        phase = "oidc-credential-rejected"
        if not _TOKEN.fullmatch(credential):
            raise Unavailable()
        query = (base.query + "&" if base.query else "") + "audience=" + quote(audience, safe="")
        url = urlunsplit((base.scheme, base.netloc, path, query, ""))
        req = Request(url, method="GET", headers={"Authorization": "Bearer " + credential,
                                                  "Accept": "application/json", "Cache-Control": "no-store"})
        phase = "oidc-transport"
        with build_opener(ProxyHandler({}), _NoRedirect()).open(req, timeout=4) as reply:
            phase = "oidc-response"
            if reply.status != 200 or reply.geturl() != url or reply.headers.get_content_type() != "application/json":
                raise Unavailable()
            raw = reply.read(16_385)
        if not 1 <= len(raw) <= 16_384:
            raise Unavailable()
        token = json.loads(raw)["value"]
        if type(token) is not str or not 1 <= len(token) <= 8192:
            raise Unavailable()
        return token
    except OidcReadUnavailable:
        raise
    except Exception:
        raise OidcReadUnavailable(phase) from None


def _write_private_candidate(folder, candidate):
    # No raw marker identity, stable selector, credentials, or synthesized metadata in staged files.
    if candidate.action == "invalidate":
        if candidate.png is not None or candidate.profile is not None:
            raise Unavailable()
        files = {}
    elif candidate.action == "current" and type(candidate.png) is bytes and type(candidate.profile) is bytes:
        files = {"cursor.png": candidate.png, "cursor.pointify": candidate.profile}
    else:
        raise Unavailable()
    digests = {name: hashlib.sha256(blob).hexdigest() for name, blob in files.items()}
    meta = json.dumps({"schema": 1, "kind": "regular", "action": candidate.action, "sha256": digests},
                      sort_keys=True, separators=(",", ":")).encode("ascii")
    for name, blob in (files | {"candidate.json": meta}).items():
        path = folder / name
        with open(path, "xb", opener=_open_private) as output:
            output.write(blob)
        if hashlib.sha256(path.read_bytes()).digest() != hashlib.sha256(blob).digest():
            raise Unavailable()
    return candidate.action


def _open_private(path, flags):
    return os.open(path, flags, 0o600)


def prepare_from_workflow(env):
    if not _approved(env):
        raise Unavailable()
    stable = env.get("GALLERY_SELECTOR")
    if type(stable) is not str or not _SELECTOR.fullmatch(stable):
        raise Unavailable()
    token = None

    def sealed_token(audience):
        nonlocal token
        if audience != AUDIENCE:
            raise Unavailable()
        if token is None:
            token = _request_token(env, audience)
        return token

    return prepare_current_regular_gallery_event(stable, sealed_token)


def main(env):
    try:
        candidate = prepare_from_workflow(env)
        with tempfile.TemporaryDirectory(prefix="pointify-regular-review-", dir=env["RUNNER_TEMP"]) as folder:
            action = _write_private_candidate(Path(folder), candidate)
    except (Unavailable, KeyError, OSError, TypeError, ValueError):
        raise SystemExit("Regular review proof unavailable; the existing gallery was not changed.") from None
    if action == "invalidate":
        print("Regular invalidation verified. No cached files or public writes.")
    else:
        print("Regular exact per-item files verified for review. No public writes.")


if __name__ == "__main__":
    main(os.environ)
