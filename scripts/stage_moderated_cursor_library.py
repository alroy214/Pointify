"""Compose the existing verified reader, release confirmer, and moderated docs plan.

The candidate sink is supplied by the protected job. This module never edits main,
opens a PR, adds permissions, creates a release, or deletes an asset.
"""
from copy import deepcopy

from library_release_assets import LIBRARY_RELEASE, Unavailable, confirm_library_assets
from read_public_cursor_library import read_verified_library_snapshot
from render_creator_github_files import (
    LIBRARY_DIR, LIBRARY_RELEASE as RENDERER_RELEASE, STEM, render_public_cursor_library,
)


def stage_moderated_library(*, release, read_moderated_stems, stage_candidate, upload=False,
                            read_current_snapshot=None, read_manifest=None, read_catalog=None, read_file=None,
                            captured_snapshot=None):
    """Stage the renderer's unchanged (files, stale paths, retired stems) contract.

    The prior inventory must come from the already approved library destination.
    A sink may only stage that plan for normal review; retirement is not executed
    by this function. A supplied read_current_snapshot must reauthorize the
    exact inventory before each use; it is not an already cached result.
    No cross-service atomicity is offered.
    """
    if (not callable(read_moderated_stems) or not callable(stage_candidate)
            or type(upload) is not bool or LIBRARY_RELEASE != RENDERER_RELEASE):
        raise Unavailable()

    if captured_snapshot is not None and (upload or not callable(captured_snapshot)
                                          or not callable(read_current_snapshot)):
        raise Unavailable()

    legacy_readers = (read_manifest, read_catalog, read_file)
    if read_current_snapshot is not None:
        if not callable(read_current_snapshot) or any(reader is not None for reader in legacy_readers):
            raise Unavailable()
        snapshot = read_current_snapshot
    else:
        if not all(callable(reader) for reader in legacy_readers):
            raise Unavailable()

        def snapshot():
            return read_verified_library_snapshot(
                read_manifest=read_manifest, read_catalog=read_catalog, read_file=read_file,
            )

    def previous():
        stems = read_moderated_stems()
        if type(stems) is not frozenset or any(type(x) is not str or not STEM.fullmatch(x) for x in stems):
            raise Unavailable()
        return stems

    try:
        original = deepcopy(snapshot() if captured_snapshot is None else captured_snapshot())
        previous_stems = previous()

        def current_snapshot():
            latest = snapshot()
            if latest != original:
                raise Unavailable()
            return latest

        # Verify the actual renderer schema before authorizing even optional uploads.
        regular, expert, _ = original
        expected = {row["row"]["stem"] + "." + suffix: row[key]
                    for source in (regular, expert) for row in source["rows"]
                    for suffix, key in (("png", "pngDigest"), ("pointify", "profileDigest"))}
        render_public_cursor_library(regular=regular, expert=expert, public_assets=expected,
                                     previous_stems=previous_stems)

        # The public release path is read-only; plan locally, but re-authorize the
        # exact current inventory directly before the sole candidate-branch write.
        confirm_input = current_snapshot if captured_snapshot is None else lambda: deepcopy(original)
        confirmed = confirm_library_assets(release, confirm_input, upload=upload)
        if confirmed != expected:
            raise Unavailable()
        plan = render_public_cursor_library(regular=regular, expert=expert, public_assets=confirmed,
                                            previous_stems=previous_stems)
        files, stale, retired = plan
        if (f"{LIBRARY_DIR}/README.md" not in files
                or any(path != f"{LIBRARY_DIR}/README.md"
                       and not _cursor_path(path) for path in files)
                or any(not _cursor_path(path) or path in files for path in stale)):
            raise Unavailable()
        # The confirmer already re-lists the release and revalidates Render; do the
        # final Render read immediately before staging, not after the candidate write.
        if previous() != previous_stems:
            raise Unavailable()
        current_snapshot()
    except Exception:
        raise Unavailable() from None
    # Sink consumes the existing renderer result, not a bespoke network protocol.
    return stage_candidate(files, stale, retired)


def _cursor_path(path):
    prefix = LIBRARY_DIR + "/cursors/"
    return (type(path) is str and path.startswith(prefix) and path.endswith(".md")
            and STEM.fullmatch(path[len(prefix):-3]) is not None)
