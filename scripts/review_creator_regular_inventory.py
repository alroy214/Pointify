"""Protected, read-only one-creator Regular inventory review; never a writer."""
import json
import os
import re
from collections import Counter
from pathlib import Path
from time import monotonic
from urllib.error import HTTPError, URLError
from urllib.request import ProxyHandler, Request, build_opener

from library_release_assets import LIBRARY_RELEASE, Unavailable
from prepare_regular_gallery_workflow import _mint_job_token
from read_public_cursor_library import ORIGIN
from regular_render_gallery_preflight import _NoRedirect, _TOKEN, _pairs
from review_missing_public_pairs import (ALIAS, HEX, STEM, REGULAR_KINDS, MAX_BATCH, MAX_FILE,
    ReconciliationUnavailable, _int, _match, _shape, creator_regular_keys, reconcile_creator_regular)
from review_public_ledger_bootstrap import DOCS, _public_context, _text, read_live_public_context
from refresh_managed_public_cursor_library import LEDGER, _ledger_ids
from verify_public_cursor_library_workflow import AUDIENCE, _reviewed_bootstrap_revision, _VERIFY_SECONDS, _SOCKET_SECONDS

ROUTE = ORIGIN + "/api/expert/v2/gallery/library-creator-regular-inventory"
MAX_RESPONSE = 16_384
ARTIFACT_NAME = "pointify-creator-regular-review.json"

DIAGNOSTIC_PHASES = frozenset(['workflow-flags','workflow-identity','reviewed-alias','oidc-request','github-inventory-before','github-inventory-after','github-context-main','github-main-response-shape','github-main-mismatch','github-read-token','github-context-release','github-context-assets','github-context-index','github-context-details','github-context-ledger','github-context-recheck','github-context-parse','github-ledger-parse','github-ledger-identity','source-discovery-before','source-target-proof','source-discovery-after','reconciliation','artifact'])


class ReviewPhaseUnavailable(Unavailable):
    def __init__(self, phase, reason=None):
        self.phase = phase if phase in DIAGNOSTIC_PHASES else "review-unavailable"
        self.reason = reason if reason in GITHUB_READ_REASONS else None
        super().__init__(self.phase)


class ScopeUnavailable(Unavailable):
    """Only explicit backend 503; unresolved target batch, never a retry grant."""


def _request(alias, revision=None, targets=()):
    if not _match(alias, ALIAS) or type(targets) is not tuple or len(targets) > MAX_BATCH:
        raise Unavailable()
    if not targets and revision is not None or targets and not _match(revision, HEX):
        raise Unavailable()
    found = []
    for kind, ident in targets:
        if type(kind) is not str or kind not in REGULAR_KINDS or not _match(ident, ALIAS):
            raise Unavailable()
        found.append((kind, ident))
    if len({k for k, _ in found}) > 1 or len({i for _, i in found}) != len(found):
        raise Unavailable()
    return {"schema":1, "creatorAlias":alias, "expectedRevision":revision,
            "targets":[{"type":k, "publicId":i} for k, i in sorted(found)]}


def _decode(body, alias, revision=None, targets=()):
    _request(alias, revision, targets)
    if type(body) is not bytes or not 1 <= len(body) <= MAX_RESPONSE:
        raise Unavailable()
    try:
        data = json.loads(body.decode("ascii"), object_pairs_hook=_pairs)
        if not targets:
            creator_regular_keys(data, alias=alias)
            return data
        _shape(data, ("schema", "kind", "creatorAlias", "revision", "rows"))
        if (type(data["schema"]) is not int or data["schema"] != 1
                or data["kind"] != "creator-regular-exact-proof-scope" or data["creatorAlias"] != alias
                or data["revision"] != revision or type(data["rows"]) is not list
                or len(data["rows"]) != len(targets)):
            raise Unavailable()
        for (kind, ident), row in zip(sorted(targets), data["rows"], strict=True):
            _shape(row, ("type", "creatorAlias", "publicId", "revision", "status", "stem",
                         "pngSha256", "profileSha256", "pngSize", "profileSize"))
            if (row["type"] != kind or row["publicId"] != ident or row["creatorAlias"] != alias
                    or row["revision"] != revision or row["status"] != "verified"
                    or not _match(row["stem"], STEM) or not _match(row["pngSha256"], HEX)
                    or not _match(row["profileSha256"], HEX) or not _int(row["pngSize"], MAX_FILE)
                    or not _int(row["profileSize"], MAX_FILE)):
                raise Unavailable()
        return data["rows"]
    except (ReconciliationUnavailable, KeyError, TypeError, ValueError, UnicodeError):
        raise Unavailable() from None


def _check(deadline):
    if monotonic() >= deadline:
        raise Unavailable()


GITHUB_API = "https://api.github.com/repos/alroy214/Pointify"
# GitHub installation access tokens are opaque; the stateless format can contain JWT separators.
# Keep only RFC 6750 bearer characters and a bounded header, not a fixed token format.
GITHUB_TOKEN = re.compile(r"[A-Za-z0-9._~+/-]+=*")
GITHUB_TOKEN_MAX = 8192
GITHUB_READ_REASONS = frozenset(("github-read-token", "github-read-path", "github-http-forbidden",
    "github-http-throttled", "github-http-other", "github-redirect", "github-transport",
    "github-response-shape"))


class ScopedGithubUnavailable(Unavailable):
    def __init__(self, reason):
        self.reason = reason if reason in GITHUB_READ_REASONS else "github-response-shape"
        super().__init__(self.reason)


def _scoped_github_reader(token, reviewed, *, deadline):
    """Only owner job's existing contents:read token, fixed public repo GETs."""
    if (type(token) is not str or not 20 <= len(token) <= GITHUB_TOKEN_MAX
            or GITHUB_TOKEN.fullmatch(token) is None):
        raise ScopedGithubUnavailable("github-read-token")
    if type(reviewed) is not str or re.fullmatch(r"[a-f0-9]{40}", reviewed) is None:
        raise ScopedGithubUnavailable("github-read-path")
    release_id = None
    root = "/contents/" + DOCS
    paths = {"/git/ref/heads/main", "/releases/tags/community-cursor-library", *(
        root + suffix + "?ref=" + reviewed for suffix in ("/README.md", "/cursors", "/asset-index.json"))}
    page_pattern = re.compile(re.escape(root + "/cursors/") + r"cursor-[a-f0-9]{64}[.]md" + re.escape("?ref=" + reviewed))
    def get(path, *, allow_missing=False):
        nonlocal release_id
        release_paths = {f"/releases/{release_id}/assets?per_page=100&page={n}" for n in (1, 2)} if release_id else set()
        if (type(path) is not str or (path not in paths and path not in release_paths and page_pattern.fullmatch(path) is None)
                or (allow_missing and path != root + "/asset-index.json?ref=" + reviewed)):
            raise ScopedGithubUnavailable("github-read-path")
        _check(deadline)
        url = GITHUB_API + path
        request = Request(url, method="GET", headers={"Authorization": "Bearer " + token,
            "Accept": "application/vnd.github+json", "User-Agent": "Pointify-scoped-public-ledger-audit",
            "X-GitHub-Api-Version": "2022-11-28", "Cache-Control": "no-cache, no-store"})
        try:
            with build_opener(ProxyHandler({}), _NoRedirect()).open(request, timeout=min(12, deadline-monotonic())) as reply:
                if reply.geturl() != url:
                    raise ScopedGithubUnavailable("github-redirect")
                if reply.status != 200 or reply.headers.get_content_type() != "application/json" or reply.headers.get_all("Content-Encoding"):
                    raise ScopedGithubUnavailable("github-response-shape")
                result = reply.read(500_001)
                _check(deadline)
            if type(result) is not bytes or not 1 <= len(result) <= 500_000:
                raise ScopedGithubUnavailable("github-response-shape")
            data = json.loads(result, object_pairs_hook=_pairs)
            if path == "/releases/tags/community-cursor-library":
                current = data.get("id") if type(data) is dict else None
                if (type(current) is not int or current <= 0 or (release_id is not None and current != release_id)
                        or data.get("tag_name") != "community-cursor-library" or data.get("draft") is not False
                        or data.get("prerelease") is not True):
                    raise ScopedGithubUnavailable("github-response-shape")
                release_id = current
            return data
        except HTTPError as error:
            if error.geturl() != url or 300 <= error.code < 400:
                raise ScopedGithubUnavailable("github-redirect") from None
            if allow_missing and error.code == 404:
                return None
            reason = {403: "github-http-forbidden", 429: "github-http-throttled"}.get(error.code, "github-http-other")
            raise ScopedGithubUnavailable(reason) from None
        except (OSError, URLError, TimeoutError):
            raise ScopedGithubUnavailable("github-transport") from None
        except (TypeError, ValueError, UnicodeError):
            raise ScopedGithubUnavailable("github-response-shape") from None
    return get


def _post(token, data, *, deadline):
    if type(token) is not str or not 1 <= len(token) <= 8192 or _TOKEN.fullmatch(token) is None:
        raise Unavailable()
    _check(deadline)
    body = json.dumps(data, sort_keys=True, separators=(",", ":")).encode("ascii")
    request = Request(ROUTE, method="POST", data=body, headers={"Authorization":"Bearer "+token,
                      "Accept":"application/json", "Content-Type":"application/json", "Cache-Control":"no-store"})
    try:
        with build_opener(ProxyHandler({}), _NoRedirect()).open(request, timeout=min(deadline-monotonic(), _SOCKET_SECONDS)) as reply:
            if (reply.status != 200 or reply.geturl() != ROUTE or reply.headers.get_content_type() != "application/json"
                    or reply.headers.get_all("Content-Encoding")):
                raise Unavailable()
            lengths = reply.headers.get_all("Content-Length", [])
            encodings = reply.headers.get_all("Transfer-Encoding", [])
            if (len(lengths) > 1 or (lengths and encodings)
                    or (encodings and (len(encodings) != 1 or encodings[0].strip().lower() != "chunked"))):
                raise Unavailable()
            advertised = None
            if lengths:
                text = lengths[0]
                if not text.isascii() or not text.isdecimal() or len(text) > 5 or not 1 <= int(text) <= MAX_RESPONSE:
                    raise Unavailable()
                advertised = int(text)
            result = bytearray()
            while len(result) <= MAX_RESPONSE:
                _check(deadline)
                chunk = reply.read1(min(8192, MAX_RESPONSE + 1 - len(result)))
                _check(deadline)
                if type(chunk) is not bytes or len(chunk) > 8192:
                    raise Unavailable()
                if not chunk:
                    if not result or (advertised is not None and len(result) != advertised):
                        raise Unavailable()
                    return bytes(result)
                result.extend(chunk)
                if advertised is not None and len(result) > advertised:
                    raise Unavailable()
            raise Unavailable()
    except HTTPError as error:
        if error.code == 503 and error.geturl() == ROUTE:
            raise ScopeUnavailable() from None
        raise Unavailable() from None
    except (OSError, URLError, TimeoutError, ValueError):
        raise Unavailable() from None


def _read_inventory(expected_main, note=lambda _: None, get_json=None):
    context = read_live_public_context(expected_main=expected_main, note=note, get_json=get_json)
    note("github-context-parse")
    commit, release_id, observed, _, browsed, _ = _public_context(context[:5])
    pages = context[3]
    note("github-ledger-parse")
    ledger = _ledger_ids(_text(LEDGER, commit, get_json=get_json) if context[5] is True else None, release_id, set(pages))
    note("github-ledger-identity")
    if any(observed.get(name) != identity for name, identity in ledger.items()):
        raise Unavailable()
    def rows(assets):
        return [{"name":name,"id":ident,"size":size,"sha256":digest}
                for name, (ident, size, digest) in sorted(assets.items())]
    exact_details = [stem for stem, page in pages.items() if all(
        LIBRARY_RELEASE+stem+"."+suffix in page for suffix in ("png", "pointify"))]
    return {"complete":True, "main":commit, "releaseTag":"community-cursor-library", "releaseId":release_id,
            "assets":rows(observed), "ledger":rows(ledger), "browsed":sorted(browsed),
            "details":sorted(pages), "detailPairs":sorted(exact_details)}


def review(alias, fetch, read_inventory, note=lambda _: None):
    """Scope only, immutable inventory and candidate revision bracket, no mutation."""
    note("github-inventory-before")
    before_inventory = read_inventory()
    note("source-discovery-before")
    before = _decode(fetch(_request(alias)), alias)
    revision = before["revision"]
    keys = creator_regular_keys(before, alias=alias)
    batches = []
    for kind in sorted(REGULAR_KINDS):
        ids = tuple((k, ident) for _, k, ident in keys if k == kind)
        for offset in range(0, len(ids), MAX_BATCH):
            targets = ids[offset:offset+MAX_BATCH]
            note("source-target-proof")
            try:
                proof = _decode(fetch(_request(alias, revision, targets)), alias, revision, targets)
            except ScopeUnavailable:
                # Only a confirmed 503 is classified unresolved. No retry, no
                # guessed pair; malformed/auth failures abort the whole review.
                proof = [{"type":k,"creatorAlias":alias,"publicId":i,"revision":revision,"status":"unresolved"}
                         for k, i in targets]
            batches.append(proof)
    note("source-discovery-after")
    after = _decode(fetch(_request(alias)), alias)
    note("github-inventory-after")
    after_inventory = read_inventory()
    note("reconciliation")
    try:
        return reconcile_creator_regular(before, batches, after, before_inventory, after_inventory, alias=alias)
    except ReconciliationUnavailable:
        raise Unavailable() from None


def run_from_workflow(env):
    phase = "workflow-flags"
    def note(label):
        nonlocal phase
        phase = label if label in DIAGNOSTIC_PHASES else "review-unavailable"
    try:
        if env.get("POINTIFY_LIBRARY_REVIEW_BOOTSTRAP") != "false" or env.get("POINTIFY_LIBRARY_PREPARE_BOOTSTRAP") != "false":
            raise Unavailable()
        note("workflow-identity")
        reviewed = _reviewed_bootstrap_revision(env)
        note("reviewed-alias")
        alias = env.get("POINTIFY_LIBRARY_CREATOR_ALIAS")
        _request(alias)
        deadline = monotonic() + _VERIFY_SECONDS
        note("oidc-request")
        token = _mint_job_token(env, AUDIENCE)
        note("github-read-token")
        get_json = _scoped_github_reader(env.get("POINTIFY_LIBRARY_GITHUB_READ_TOKEN"), reviewed, deadline=deadline)
        def inventory():
            _check(deadline)
            result = _read_inventory(reviewed, note=note, get_json=get_json)
            _check(deadline)
            return result
        report = review(alias, lambda body: _post(token, body, deadline=deadline), inventory, note=note)
        _check(deadline)
        return report
    except ScopedGithubUnavailable as error:
        raise ReviewPhaseUnavailable(phase, error.reason) from None
    except (Unavailable, ReconciliationUnavailable, TypeError, ValueError, KeyError, OSError):
        raise ReviewPhaseUnavailable(phase) from None


def main(env):
    try:
        report = run_from_workflow(env)
        body = json.dumps(report, sort_keys=True, separators=(",", ":")).encode("ascii")
        if not 1 <= len(body) <= 32_768 or report["authorizesWrites"] is not False:
            raise Unavailable()
        path = Path(env["RUNNER_TEMP"]) / ARTIFACT_NAME
        with path.open("xb") as file:
            file.write(body)
    except ReviewPhaseUnavailable as error:
        reason = " / " + error.reason if error.reason else ""
        raise SystemExit(f"Scoped Regular inventory review unavailable: {error.phase}{reason}. No publication or adoption.") from None
    except (Unavailable, ReconciliationUnavailable, TypeError, ValueError, KeyError, OSError):
        raise SystemExit("Scoped Regular inventory review unavailable: artifact. No publication or adoption.") from None
    counts = Counter(row["classification"] for row in report["rows"])
    print("Reviewed creator Regular scope only; global/Expert coverage not asserted.")
    for label in ("already-linked-current", "missing-both", "exact-unlinked", "partial-or-mismatched", "unresolved"):
        print(f"{label}: {counts[label]}")
    print(f"Unidentified candidates: {report['unidentifiedCount']}. Zero writes or adoption authorized.")


if __name__ == "__main__":
    main(os.environ)
