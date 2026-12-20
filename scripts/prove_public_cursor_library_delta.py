"""Read-only proof of the public library delta; never stages or publishes it."""
from dataclasses import dataclass
import json
import os

from github_cursor_library_candidate import LibraryCandidate, MAX_FILES, _sha
from library_release_assets import LibraryRelease, STEM, Unavailable, _asset, _manifest, valid_github_job_bearer
from publish_github_gallery import GitHub
from render_creator_github_files import render_public_cursor_library
from verify_public_cursor_library_workflow import _open_verified_session

MAX_TRACKED_STEMS = MAX_FILES


class _LibraryGitHubRead(GitHub):
    def call(self, method, path, **kwargs):
        if method != "GET" or kwargs.get("data") is not None or kwargs.get("upload") is True:
            raise Unavailable()
        return super().call(method, path, **kwargs)


class _LibraryReleaseRead(LibraryRelease):
    def _call(self, method, url, data=None, content_type="application/json"):
        if method != "GET" or data is not None:
            raise Unavailable()
        return super()._call(method, url, data, content_type)


class _ModeratedLibraryRead(LibraryCandidate):
    def read_moderated_stems(self):
        """Accept the already published creators tree as layout, never as authority."""
        self.assert_current_main()
        docs = self._subtree(self._tree_for(self.main), "docs")
        if docs is None:
            raise Unavailable()
        managed = self._subtree(docs, "community-cursor-library")
        if managed is None:
            raise Unavailable()
        entries = self._entries(managed)
        readme = entries.get("README.md", {})
        if (readme.get("type") != "blob" or readme.get("mode") != "100644"
                or entries.keys() - {"README.md", "cursors", "creators"}):
            raise Unavailable()
        for name in ("cursors", "creators"):
            item = entries.get(name)
            if item is not None and (item.get("type") != "tree" or item.get("mode") != "040000"):
                raise Unavailable()
        prior = set()
        if cursors := entries.get("cursors"):
            for name, blob in self._entries(cursors["sha"]).items():
                if (not name.endswith(".md") or not STEM.fullmatch(name[:-3])
                        or blob.get("type") != "blob" or blob.get("mode") != "100644"):
                    raise Unavailable()
                prior.add(name[:-3])
        if len(prior) > MAX_TRACKED_STEMS:
            raise Unavailable()
        return frozenset(prior)

    def stage(self, *_args, **_kwargs):
        raise Unavailable()


@dataclass(frozen=True)
class DeltaProof:
    current_cursors: int
    new_cursor_pages: int
    stale_cursor_pages: int
    missing_current_assets: int
    stale_direct_downloads: int
    unclassified_release_assets: int


def _verified_release_inventory(release):
    ident = release.release_id()
    rows = release.list_assets(ident)
    if type(rows) is not dict or len(rows) > MAX_TRACKED_STEMS * 2:
        raise Unavailable()
    fingerprint = {}
    seen = set()
    for name, row in rows.items():
        observed, asset_id, size, digest = _asset(row)
        if name != observed or asset_id in seen:
            raise Unavailable()
        seen.add(asset_id)
        fingerprint[name] = (asset_id, size, digest)
    return ident, fingerprint


def prove_library_delta(verified_bundle, *, assert_fresh, read_moderated_stems, release, assert_current_main):
    """Use one verified bundle and a final independent exact proof. Output counts only."""
    if (type(verified_bundle) is not tuple or len(verified_bundle) != 3
            or not all(map(callable, (assert_fresh, read_moderated_stems, assert_current_main)))):
        raise Unavailable()
    assert_current_main()
    prior = read_moderated_stems()
    if (type(prior) is not frozenset or len(prior) > MAX_TRACKED_STEMS
            or any(type(stem) is not str or not STEM.fullmatch(stem) for stem in prior)):
        raise Unavailable()
    regular, expert, _ = verified_bundle
    _, expected, payloads = _manifest(lambda: verified_bundle)
    render_public_cursor_library(regular=regular, expert=expert, public_assets=expected, previous_stems=prior)
    current = {name.split(".", 1)[0] for name in expected}
    if len(current) > MAX_TRACKED_STEMS:
        raise Unavailable()
    release_id, inventory = _verified_release_inventory(release)
    if any(inventory[name][1:] != (len(payloads[name]), expected[name]) for name in expected.keys() & inventory.keys()):
        raise Unavailable()
    stale = prior - current
    extras = inventory.keys() - expected.keys()
    direct = {name for name in extras if name.split(".", 1)[0] in stale}
    result = DeltaProof(len(current), len(current - prior), len(stale),
                        len(expected.keys() - inventory.keys()), len(direct), len(extras - direct))
    if _verified_release_inventory(release) != (release_id, inventory):
        raise Unavailable()
    assert_current_main()
    # Deliberately last. This is not a lock across Firestore and GitHub.
    assert_fresh()
    return result


def read_delta_from_workflow(env):
    main = _sha(env.get("GITHUB_SHA"))
    token = env.get("GH_TOKEN")
    if not valid_github_job_bearer(token):
        raise Unavailable()
    # Same OIDC audience/repo/main/workflow/environment as ordinary verification.
    bundle, assert_fresh = _open_verified_session(env, capture=True, defer_initial_refresh=True)
    reader = _ModeratedLibraryRead(_LibraryGitHubRead(token, main), main, open_review=False)
    release = _LibraryReleaseRead(token)
    return prove_library_delta(bundle, assert_fresh=assert_fresh, read_moderated_stems=reader.read_moderated_stems,
                               release=release, assert_current_main=reader.assert_current_main)


def main(env):
    try:
        report = read_delta_from_workflow(env)
    except Exception:
        raise SystemExit("Complete current library delta could not be verified. Nothing was modified.") from None
    print(json.dumps(report.__dict__, sort_keys=True))
    print("Read-only proof. A stale direct release download is not revoked by unlisting its page.")


if __name__ == "__main__":
    main(os.environ)
