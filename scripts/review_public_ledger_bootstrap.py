"""No-write review of a fresh, canonical bootstrap for the public gallery ledger."""
import base64
from hashlib import sha256
import json
import re
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from library_release_assets import LIBRARY_RELEASE, STEM, Unavailable, _manifest
from refresh_managed_public_cursor_library import _ledger_text, _row_identity

API = "https://api.github.com/repos/alroy214/Pointify"
DOCS = "docs/community-cursor-library"
PAIR_SUFFIXES = ("png", "pointify")


def _observed(rows):
    if type(rows) is not list or len(rows) > 160:
        raise Unavailable()
    assets = {}
    seen = set()
    for row in rows:
        name, details = _row_identity(row)
        if name in assets or details[0] in seen:
            raise Unavailable()
        assets[name] = details
        seen.add(details[0])
    return assets


def _public_context(source):
    if type(source) is not tuple or len(source) != 5:
        raise Unavailable()
    commit, release_id, readme, detail_pages, rows = source
    if (type(commit) is not str or not re.fullmatch(r"[a-f0-9]{40}", commit) or
            type(release_id) is not int or release_id <= 0 or type(readme) is not str or
            type(detail_pages) is not dict or len(detail_pages) > 80):
        raise Unavailable()
    browsed = frozenset(re.findall(r"\]\(cursors/(cursor-[a-f0-9]{64})\.md\)", readme))
    if any(type(k) is not str or not STEM.fullmatch(k) or type(v) is not str for k, v in detail_pages.items()):
        raise Unavailable()
    observed = _observed(rows)
    paired = frozenset(name.rsplit(".", 1)[0] for name in observed if all(
        name.rsplit(".", 1)[0] + "." + suffix in observed for suffix in PAIR_SUFFIXES))
    linked = frozenset(stem for stem in browsed & paired & detail_pages.keys() if
                       all(LIBRARY_RELEASE + stem + "." + suffix in detail_pages[stem]
                           for suffix in PAIR_SUFFIXES))
    return commit, release_id, observed, linked, browsed, paired


def inspect_bootstrap(bundle, *, assert_fresh, read_public_context):
    """Return a proposed ledger in memory only; no stage, upload, or retirement.

    `bundle` must come from the existing in-process OIDC-authenticated complete
    current snapshot adapter, not an action parameter or an external JSON file.
    `assert_fresh` must revalidate the same exact Render manifest. The public
    reader returns a fresh immutable main/release snapshot on every call,
    with a sixth flag set to False only for an exact missing public ledger.
    """
    if type(bundle) is not tuple or not callable(assert_fresh) or not callable(read_public_context):
        raise Unavailable()
    _, expected, payloads = _manifest(lambda: bundle)
    first = read_public_context()
    if type(first) is not tuple or len(first) != 6 or first[5] is not False:
        raise Unavailable()  # not an initial bootstrap; never replace an existing or unknown ledger
    _, release_id, inventory, linked, browsed, paired = _public_context(first[:5])
    eligible = {}
    canonical = {name.rsplit(".", 1)[0] for name in expected}
    def exact_pair(stem):
        return all(inventory[name][1:] == (len(payloads[name]), expected[name]) and
                   sha256(payloads[name]).hexdigest() == expected[name]
                   for name in (stem + "." + suffix for suffix in PAIR_SUFFIXES))

    for stem in sorted(canonical & linked):
        if exact_pair(stem):
            for suffix in PAIR_SUFFIXES:
                name = stem + "." + suffix
                eligible[name] = inventory[name]
    not_linked = paired - linked
    unlinked_exact = sum(exact_pair(stem) for stem in not_linked & canonical)
    assert_fresh()
    if read_public_context() != first:  # main/tree and every asset identity must still match
        raise Unavailable()
    assert_fresh()
    accepted = len(eligible) // 2
    return {
        "eligible_pairs": accepted,
        "current_unmatched_pairs": len(canonical) - accepted,
        "existing_unadopted_pairs": len(paired) - accepted,
        "browse_without_exact_pair": len(browsed - linked),
        "unlinked_exact_current_pairs": unlinked_exact,
        "unlinked_current_mismatched_pairs": len(not_linked & canonical) - unlinked_exact,
        "unlinked_no_current_pair": len(not_linked - canonical),
        "proposed_ledger": _ledger_text(release_id, eligible) if eligible else None,
    }


def _public_json(path, *, allow_missing=False):
    req = Request(API + path, headers={
        "Accept": "application/vnd.github+json", "User-Agent": "Pointify-public-ledger-audit",
        "X-GitHub-Api-Version": "2022-11-28",
    })
    try:
        with urlopen(req, timeout=12) as response:
            if response.geturl() != API + path:
                raise Unavailable()
            content = response.read(500_001)
    except HTTPError as error:
        if allow_missing and error.code == 404 and error.geturl() == API + path:
            return None
        raise Unavailable() from None
    if len(content) > 500_000:
        raise Unavailable()
    return json.loads(content)


def _text(path, sha, *, get_json=None):
    get = _public_json if get_json is None else get_json
    row = get(f"/contents/{path}?ref={sha}")
    if row.get("type") != "file" or row.get("encoding") != "base64":
        raise Unavailable()
    return base64.b64decode(row["content"]).decode()


def _release_assets(release_id, *, get_json=None):
    get = _public_json if get_json is None else get_json
    if type(release_id) is not int or release_id <= 0:
        raise Unavailable()
    first = get(f"/releases/{release_id}/assets?per_page=100&page=1")
    if type(first) is not list or len(first) > 100:
        raise Unavailable()
    if len(first) < 100:
        return first
    second = get(f"/releases/{release_id}/assets?per_page=100&page=2")
    if type(second) is not list or len(first) + len(second) > 160:
        raise Unavailable()
    return first + second


def read_live_public_context(*, expected_main=None, note=lambda _: None, get_json=None):
    """Current main and fixed release inventory, with no write path; anonymous by default."""
    get = _public_json if get_json is None else get_json
    text = _text if get_json is None else lambda path, sha: _text(path, sha, get_json=get_json)
    assets = _release_assets if get_json is None else lambda release_id: _release_assets(release_id, get_json=get_json)
    note("github-context-main")
    try:
        sha = get("/git/ref/heads/main")["object"]["sha"]
        if type(sha) is not str or not re.fullmatch(r"[a-f0-9]{40}", sha):
            raise ValueError()
    except (KeyError, TypeError, ValueError):
        note("github-main-response-shape")
        raise Unavailable() from None
    if expected_main is not None and sha != expected_main:
        note("github-main-mismatch")
        raise Unavailable()
    note("github-context-release")
    release = get("/releases/tags/community-cursor-library")
    if (release.get("draft") is not False or release.get("prerelease") is not True or
            release.get("tag_name") != "community-cursor-library"):
        raise Unavailable()
    release_id = release["id"]
    note("github-context-assets")
    inventory = assets(release_id)
    note("github-context-index")
    index = text(f"{DOCS}/README.md", sha)
    note("github-context-details")
    details = get(f"/contents/{DOCS}/cursors?ref={sha}")
    if type(details) is not list or len(details) > 80:
        raise Unavailable()
    pages = {}
    for row in details:
        name = row["name"]
        if row["type"] != "file" or not name.endswith(".md") or not STEM.fullmatch(name[:-3]) or name[:-3] in pages:
            raise Unavailable()
        pages[name[:-3]] = text(f"{DOCS}/cursors/{name}", sha)
    note("github-context-ledger")
    ledger = get(f"/contents/{DOCS}/asset-index.json?ref={sha}", allow_missing=True)
    note("github-context-recheck")
    refreshed = get("/releases/tags/community-cursor-library")
    if (get("/git/ref/heads/main")["object"]["sha"] != sha or
            refreshed["id"] != release_id or refreshed.get("draft") is not False or
            refreshed.get("prerelease") is not True or refreshed.get("tag_name") != "community-cursor-library" or
            _observed(assets(release_id)) != _observed(inventory)):
        raise Unavailable()
    return sha, release_id, index, pages, inventory, ledger is not None


def observe_live_github_inventory():
    """Anonymous inventory only. This intentionally authorizes zero entries."""
    context = read_live_public_context()
    _, _, assets, linked, browsed, paired = _public_context(context[:5])
    print(f"Public GitHub inventory: {len(assets)} files, {len(paired)} complete pairs, {len(context[3])} detail pages, "
          f"{len(browsed)} browsed, {len(linked)} browse/detail-linked pairs, "
          f"{len(paired - linked)} unlinked pairs.")
    print("Existing public ledger: " + ("present" if context[5] else "absent") + ".")
    print("BOOTSTRAP UNVERIFIED: no authorized complete fresh Render bundle was read in this workflow; zero adopted.")


if __name__ == "__main__":
    try:
        observe_live_github_inventory()
    except (Unavailable, KeyError, TypeError, ValueError, OSError):
        raise SystemExit("Public GitHub inventory evidence unavailable; no assets or files were written.") from None
