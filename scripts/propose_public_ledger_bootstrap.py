"""Prepare only public, review-only bootstrap bytes; never change GitHub."""
from hashlib import sha256
from pathlib import Path

from library_release_assets import LIBRARY_RELEASE, Unavailable, _manifest
from refresh_managed_public_cursor_library import _ledger_text
from render_creator_github_files import LIBRARY_UNLISTED_STEMS, _library_source
from review_public_ledger_bootstrap import _public_context

MAX_FILE = 100_000
FILENAMES = ("README.md", "asset-index.json")
CANDIDATE_DIR = "pointify-gallery-bootstrap-review"


def build_proposal(bundle, *, assert_fresh, read_public_context, reviewed_main):
    """Compare an authenticated complete bundle with exact reviewed public docs.

    This is an initial ledger bootstrap only, not an event or approval to
    publish. Existing browse suppression is preserved byte-for-byte. No absent
    details/assets, extra files, replacement content or new names are admitted.
    """
    revision, expected, contents = _manifest(lambda: bundle)
    first = read_public_context()
    if type(first) is not tuple or len(first) != 6 or first[5] is not False:
        raise Unavailable()  # never seed over an existing or unread ledger
    commit, release, inventory, linked, browsed, pairs = _public_context(first[:5])
    _, _, readme, pages, _ = first[:5]
    if commit != reviewed_main or not expected or expected.keys() != inventory.keys():
        raise Unavailable()
    stems = set()
    groups = (
        _library_source(bundle[0], kind="vector", public_assets=expected, stems=stems),
        _library_source(bundle[1], kind="expert", public_assets=expected, stems=stems),
    )
    suppressed = stems & LIBRARY_UNLISTED_STEMS
    if set(pages) != stems or pairs != stems or browsed != stems - suppressed or linked != browsed:
        raise Unavailable()
    for named_group, (dated, undated) in zip(("Regular", "Expert"), groups, strict=True):
        for row in dated + undated:
            stem = row["stem"]
            page = pages[stem]
            if (f"\nType: {named_group}\n" not in page or any(
                    f"{LIBRARY_RELEASE}{stem}.{suffix}" not in page for suffix in ("png", "pointify"))):
                raise Unavailable()
            # Deliberately unlisted replacements remain direct-public with the
            # exact previously published, unattributed detail. Do not infer or
            # add an owner, a new title, or a browse listing for these items.
            if stem in suppressed and (named_group != "Regular" or
                    not page.startswith("# Vector\n") or "\nSample cursor\n" not in page):
                raise Unavailable()
    for name, (_, size, digest) in inventory.items():
        if expected[name] != digest or len(contents[name]) != size or sha256(contents[name]).hexdigest() != digest:
            raise Unavailable()
    files = {"README.md": readme.encode(), "asset-index.json": _ledger_text(release, inventory).encode()}
    if any(not 0 < len(data) <= MAX_FILE for data in files.values()):
        raise Unavailable()
    assert_fresh()
    if read_public_context() != first:
        raise Unavailable()
    assert_fresh()
    return files, (len(browsed), len(suppressed)), revision


def write_review_artifact(files, runner_temp):
    # Existing read-only GitHub job can upload exactly these two reviewed text
    # files to its run artifact store. No GitHub contents-write token is used.
    if type(files) is not dict or set(files) != set(FILENAMES) or any(
            type(data) is not bytes or not 0 < len(data) <= MAX_FILE for data in files.values()):
        raise Unavailable()
    parent = Path(runner_temp)
    if not parent.is_absolute() or not parent.is_dir():
        raise Unavailable()
    output = parent / CANDIDATE_DIR
    output.mkdir(mode=0o700)  # no overwrite and no reuse of an existing/symlink path
    for name in FILENAMES:
        with (output / name).open("xb") as target:
            target.write(files[name])
    return {name: sha256(files[name]).hexdigest() for name in FILENAMES}
