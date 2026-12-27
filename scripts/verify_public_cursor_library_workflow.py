"""Dedicated workflow's exact read-only Render library client."""
from copy import deepcopy
from hashlib import sha256
import json
import os
import re
from time import monotonic
from urllib.error import HTTPError, URLError
from urllib.request import ProxyHandler, Request, build_opener

from library_release_assets import MAX_TOTAL, Unavailable
from expert_library_attribution_contract import expert_proof_commitment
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


FRESH_DIAGNOSTICS = frozenset({
    "render-manifest-deadline", "render-manifest-http", "render-manifest-url",
    "render-manifest-content-type", "render-manifest-content-encoding", "render-manifest-content-length",
    "render-manifest-short-body", "render-manifest-trailing-body", "render-manifest-body",
    "render-manifest-timeout", "render-manifest-transport", "render-manifest-invalid",
    "render-manifest-revision-changed", "render-manifest-same-revision-different-bytes",
})


BUNDLE_DIAGNOSTICS = frozenset({
    "render-bundle-deadline", "render-bundle-http", "render-bundle-url",
    "render-bundle-content-type", "render-bundle-content-encoding", "render-bundle-content-length",
    "render-bundle-trailing-body", "render-bundle-body", "render-bundle-timeout",
    "render-bundle-transport", "render-bundle-payload", "render-bundle-token",
})
PROOF_DIAGNOSTICS = FRESH_DIAGNOSTICS | BUNDLE_DIAGNOSTICS | frozenset({
    "workflow-identity", "oidc-request", "render-bundle-proof", "render-manifest-freshness",
})


class _BundleUnavailable(Unavailable):
    def __init__(self, reason):
        self.reason = reason if reason in BUNDLE_DIAGNOSTICS else "render-bundle-body"
        super().__init__(self.reason)


class _FreshUnavailable(Unavailable):
    def __init__(self, reason):
        self.reason = reason if reason in FRESH_DIAGNOSTICS else "render-manifest-body"
        super().__init__(self.reason)


def _checked_get(endpoint, token, *, bound, deadline, consume):
    if endpoint not in (_MANIFEST, _BUNDLE):
        raise Unavailable()
    is_manifest = endpoint == _MANIFEST
    content = "application/json" if is_manifest else "application/octet-stream"

    def fail(reason):
        if is_manifest:
            raise _FreshUnavailable("render-manifest-" + reason)
        raise _BundleUnavailable("render-bundle-" + reason)

    if type(token) is not str or not 1 <= len(token) <= 8192 or not _TOKEN.fullmatch(token):
        if not is_manifest:
            raise _BundleUnavailable("render-bundle-token")
        raise Unavailable()
    remaining = deadline - monotonic()
    if remaining <= 0:
        fail("deadline")
    req = Request(endpoint, method="GET", headers={
        "Authorization": "Bearer " + token, "Accept": content, "Cache-Control": "no-store",
    })
    try:
        with build_opener(ProxyHandler({}), _NoRedirect()).open(req, timeout=min(remaining, _SOCKET_SECONDS)) as reply:
            if reply.status != 200:
                fail("http")
            if reply.geturl() != endpoint:
                fail("url")
            if reply.headers.get_content_type() != content:
                fail("content-type")
            if reply.headers.get_all("Content-Encoding"):
                fail("content-encoding")
            lengths = reply.headers.get_all("Content-Length", [])
            encodings = reply.headers.get_all("Transfer-Encoding", [])
            if (len(lengths) > 1 or (lengths and encodings)
                    or (encodings and (not is_manifest or len(encodings) != 1
                                       or encodings[0].strip().lower() != "chunked"))):
                fail("content-length")
            if not lengths:
                if not is_manifest:
                    fail("content-length")
                advertised = None
            else:
                length = lengths[0]
                if (type(length) is not str or not length.isascii() or not length.isdecimal()
                        or len(length) > 8 or not 1 <= int(length) <= bound):
                    fail("content-length")
                advertised = int(length)
            received = 0

            def read(size):
                nonlocal received
                if monotonic() >= deadline:
                    fail("deadline")
                data = reply.read1(size)
                if monotonic() >= deadline:
                    fail("deadline")
                if type(data) is not bytes or len(data) > size:
                    fail("body")
                received += len(data)
                if is_manifest and advertised is not None and not data and received < advertised:
                    fail("short-body")
                return data

            if advertised is None:
                # Only the small JSON manifest may be delivered without a
                # length by a proxy. urllib decodes HTTP chunking; read to
                # EOF within the existing cap and original request deadline.
                body = bytearray()
                while len(body) <= bound:
                    part = read(min(_CHUNK, bound + 1 - len(body)))
                    if not part:
                        if not body:
                            fail("short-body")
                        return bytes(body)
                    body.extend(part)
                fail("content-length")
            try:
                result = consume(read, advertised)
            except _BundleUnavailable:
                raise
            except (Unavailable, ValueError, TypeError, KeyError):
                if not is_manifest:
                    raise _BundleUnavailable("render-bundle-payload") from None
                raise
            if read(1):
                fail("trailing-body")
            return result
    except HTTPError:
        fail("http")
    except TimeoutError:
        fail("timeout")
    except URLError as error:
        fail("timeout" if isinstance(error.reason, TimeoutError) else "transport")
    except OSError:
        fail("transport")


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


def _manifest_metadata(raw, *, expert_attribution=False):
    if not expert_attribution:
        revision, expected = _metadata(ManifestReply(ORIGIN, raw))
        return revision, expected, None
    value = json.loads(raw, object_pairs_hook=_pairs)
    if (type(value) is not dict or value.keys() != {"schema", "revision", "assets", "expertProofCommitment"}
            or type(value["schema"]) is not int or value["schema"] != 2
            or type(value["expertProofCommitment"]) is not str
            or re.fullmatch(r"[a-f0-9]{64}", value["expertProofCommitment"]) is None
            or json.dumps(value, sort_keys=True, separators=(",", ":")).encode("ascii") != raw):
        raise Unavailable()
    legacy = json.dumps({"schema": 1, "revision": value["revision"], "assets": value["assets"]},
                        sort_keys=True, separators=(",", ":")).encode("ascii")
    revision, expected = _metadata(ManifestReply(ORIGIN, legacy))
    return revision, expected, value["expertProofCommitment"]


def _bundle(read, advertised, *, capture=False, expert_attribution=False):
    if _take(read, len(_MAGIC)) != _MAGIC:
        raise Unavailable()
    raw_manifest = _section(read)
    revision, expected, commitment = _manifest_metadata(raw_manifest, expert_attribution=expert_attribution)
    raw_catalog = _section(read)
    value = json.loads(raw_catalog, object_pairs_hook=_pairs)
    keys = {"schema", "revision", "regular", "expert"} | ({"expertProof"} if expert_attribution else set())
    if (type(value) is not dict or value.keys() != keys or type(value["schema"]) is not int
            or value["schema"] != (2 if expert_attribution else 1) or value["revision"] != revision):
        raise Unavailable()
    regular, expert = _catalog(CatalogReply(ORIGIN, value["regular"], value["expert"]), revision, expected)
    if expert_attribution and (not capture or expert_proof_commitment(expert, value["expertProof"]) != commitment):
        raise Unavailable()
    if advertised != _PREFIX_BYTES + len(raw_manifest) + len(raw_catalog) + sum(n for n, _ in expected.values()):
        raise Unavailable()
    assets = {} if capture else None
    for name, (length, wanted) in expected.items():
        digest = sha256()
        payload = bytearray() if capture else None
        remaining = length
        while remaining:
            data = read(min(_CHUNK, remaining))
            if not data:
                raise Unavailable()
            digest.update(data)
            if payload is not None:
                payload.extend(data)
            remaining -= len(data)
        if digest.hexdigest() != wanted:
            raise Unavailable()
        if assets is not None:
            assets[name] = bytes(payload)
    result = (len(regular["rows"]), len(expert["rows"]), len(expected)) if assets is None else (regular, expert, assets)
    if expert_attribution:
        result = (*result, value["expertProof"], commitment)
    return raw_manifest, result


def _open_verified_session(env, *, capture, job_identity=_EXPECTED, audience=AUDIENCE, note=lambda _: None,
                           defer_initial_refresh=False, expert_attribution=False):
    if any(env.get(key) != value for key, value in job_identity.items()):
        note("workflow-identity")
        raise Unavailable()
    deadline = monotonic() + _VERIFY_SECONDS
    try:
        note("oidc-request")
        token = _mint_job_token(env, audience)
        note("render-bundle-proof")
        manifest, result = _checked_get(
            _BUNDLE, token, bound=_MAX_BUNDLE, deadline=deadline,
            consume=lambda read, length: _bundle(read, length, capture=capture, expert_attribution=expert_attribution),
        )

        def assert_fresh():
            try:
                note("render-manifest-freshness")
                fresh = _checked_get(_MANIFEST, token, bound=MAX_MANIFEST_BYTES, deadline=deadline, consume=_take)
                if manifest != fresh:
                    try:
                        actual, _, _ = _manifest_metadata(fresh, expert_attribution=expert_attribution)
                    except Exception:
                        raise _FreshUnavailable("render-manifest-invalid") from None
                    expected, _, _ = _manifest_metadata(manifest, expert_attribution=expert_attribution)
                    raise _FreshUnavailable("render-manifest-revision-changed" if actual != expected
                                            else "render-manifest-same-revision-different-bytes")
            except _FreshUnavailable as error:
                note(error.reason)
                raise Unavailable() from None
            except Exception:
                note("render-manifest-body")
                raise Unavailable() from None

        if not defer_initial_refresh:
            assert_fresh()
        return result, assert_fresh
    except _BundleUnavailable as error:
        note(error.reason)
        raise Unavailable() from None
    except Exception:
        raise Unavailable() from None


def verify_from_workflow(env, *, note=lambda _: None):
    # Ordinary read proof never retains the verified PNG or profile bytes.
    result, _ = _open_verified_session(env, capture=False, note=note)
    return result


def capture_library_snapshot_from_workflow(env):
    """Opt-in in-process #500 snapshot adapter, not called by the read-proof job.

    The binary stream is downloaded once. Every call revalidates its exact
    manifest with Render, before exposing detached, bounded in-memory bytes.
    A cached bundle alone never authorizes a current snapshot or mutation.
    """
    return _captured_snapshot(*_open_verified_session(env, capture=True))


def _captured_snapshot(result, assert_fresh):
    regular, expert, assets = result
    superseded = False

    def trusted_snapshot():
        nonlocal superseded
        if superseded:
            raise Unavailable()
        try:
            assert_fresh()
        except Unavailable:
            superseded = True
            raise
        return deepcopy(regular), deepcopy(expert), dict(assets)

    return trusted_snapshot


def _reviewed_bootstrap_revision(env):
    # This is a separate, explicit owner opt-in in the existing read-only job.
    # Do not mint an OIDC token on a wrong actor, code revision, or run attempt.
    reviewed = env.get("POINTIFY_LIBRARY_BOOTSTRAP_REVIEWED_SHA")
    if (type(reviewed) is not str or not re.fullmatch(r"[a-f0-9]{40}", reviewed) or
            env.get("GITHUB_SHA") != reviewed or env.get("GITHUB_WORKFLOW_SHA") != reviewed or
            env.get("GITHUB_ACTOR") != "alroy214" or env.get("GITHUB_ACTOR_ID") != "31711733" or
            env.get("GITHUB_TRIGGERING_ACTOR") != "alroy214" or env.get("GITHUB_RUN_ATTEMPT") != "1" or
            any(env.get(k) != value for k, value in _EXPECTED.items())):
        raise Unavailable()
    return reviewed


def review_bootstrap_from_workflow(env):
    reviewed = _reviewed_bootstrap_revision(env)
    from review_public_ledger_bootstrap import inspect_bootstrap, read_live_public_context

    bundle, fresh = _open_verified_session(env, capture=True, defer_initial_refresh=True)
    report = inspect_bootstrap(bundle, assert_fresh=fresh,
                               read_public_context=lambda: read_live_public_context(expected_main=reviewed))
    # Known user-approved sample titles only. Generic public captions are
    # inconclusive. The projected catalog does not carry creator identity.
    captions = [entry["row"]["caption"] for entry in bundle[0]["rows"]]
    requested = frozenset({"Mint Frame", "Amber Cut", "Ivory Tide"})
    present = len(requested.intersection(captions))
    opaque = captions.count("Vector")
    # The hypothetical ledger and public rows have no external sink.
    return (report["eligible_pairs"], report["current_unmatched_pairs"],
            report["existing_unadopted_pairs"], report["browse_without_exact_pair"],
            report["unlinked_exact_current_pairs"], report["unlinked_current_mismatched_pairs"],
            report["unlinked_no_current_pair"], present, opaque)


def prepare_bootstrap_candidate_from_workflow(env):
    reviewed = _reviewed_bootstrap_revision(env)
    from propose_public_ledger_bootstrap import build_proposal, write_review_artifact
    from review_public_ledger_bootstrap import read_live_public_context

    bundle, fresh = _open_verified_session(env, capture=True, defer_initial_refresh=True)
    files, counts, _ = build_proposal(
        bundle, assert_fresh=fresh, reviewed_main=reviewed,
        read_public_context=lambda: read_live_public_context(expected_main=reviewed),
    )
    # Final recheck just before ephemeral, scope-limited artifact bytes.
    fresh()
    result = write_review_artifact(files, env["RUNNER_TEMP"])
    return reviewed, counts, result


def main(env):
    mode = env.get("POINTIFY_LIBRARY_REVIEW_BOOTSTRAP", "false")
    prepare = env.get("POINTIFY_LIBRARY_PREPARE_BOOTSTRAP", "false")
    if prepare == "true" and mode == "true":
        try:
            reviewed, (linked, suppressed), digests = prepare_bootstrap_candidate_from_workflow(env)
        except (Unavailable, KeyError, TypeError, ValueError, OSError):
            raise SystemExit("Exact bootstrap candidate unavailable. No repository or release changes.") from None
        print(f"Prepared bounded review artifact for exact reviewed main {reviewed}: "
              f"{linked} existing linked pairs, {suppressed} intentionally unlisted pairs kept unlisted.")
        for name, digest in digests.items():
            print(f"{name} sha256 {digest}")
        print("This is a proposal only. No repository, release, or catalogue writes.")
        return
    if prepare != "false":
        raise SystemExit("Explicit owner ledger review is required for candidate preparation.")
    if mode == "true":
        try:
            match, missing, unadopted, incomplete, exact, mismatched, unknown, samples, opaque = (
                review_bootstrap_from_workflow(env))
        except (Unavailable, KeyError, TypeError, ValueError, OSError):
            raise SystemExit("Authenticated ledger review unavailable. No files, assets, or settings changed.") from None
        print(f"Authenticated ledger review: {match} eligible linked pairs, {missing} canonical pairs not eligible, "
              f"{unadopted} existing pairs not adopted, {incomplete} browsed entries without exact links.")
        print(f"Unlinked pairs: {exact} exact current bytes, {mismatched} current-name mismatches, "
              f"{unknown} with no current canonical pair. None admitted.")
        print(f"Requested Regular sample titles already present: {samples} of 3; "
              f"{opaque} Regular rows have generic captions and cannot settle a duplicate check.")
        print("Review only: zero pairs adopted. No files, assets, or settings changed.")
        return
    if mode != "false" or env.get("POINTIFY_LIBRARY_BOOTSTRAP_REVIEWED_SHA"):
        raise SystemExit("Invalid ledger review options. No publication or artifact was written.")
    notes = []
    try:
        regular, expert, files = verify_from_workflow(env, note=notes.append)
    except Unavailable:
        stage = notes[-1] if notes and notes[-1] in PROOF_DIAGNOSTICS else "proof-unavailable"
        print("Cursor-library proof failed at: " + stage)
        raise SystemExit("Complete cursor-library proof unavailable. No publication or artifact was written.") from None
    print(f"Verified complete cursor-library snapshot: {regular} Regular, {expert} Expert, {files} files. No writes.")


if __name__ == "__main__":
    main(os.environ)
