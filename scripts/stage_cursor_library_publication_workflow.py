"""Protected main-only writer: exact public asset pairs and moderated library candidate."""
import os
import re

from github_cursor_library_candidate import BRANCH, LibraryCandidate
from library_release_assets import Unavailable, _manifest
from managed_cursor_library_draft import DRAFT_MAX_FILES, DraftLibraryRelease, confirm_private_draft_assets
from publish_github_gallery import GitHub
from stage_moderated_cursor_library import stage_moderated_library
from verify_public_cursor_library_workflow import _EXPECTED, _captured_snapshot, _open_verified_session

WORKFLOW_REF = "alroy214/Pointify/.github/workflows/community-cursor-library-publish.yml@refs/heads/main"
AUDIENCE = "urn:pointify:render:preview:gallery-library-writer:v1"
WRITER_ID = _EXPECTED | {"GITHUB_WORKFLOW_REF": WORKFLOW_REF, "GITHUB_ACTOR_ID": "31711733",
                         "GITHUB_TRIGGERING_ACTOR": "alroy214"}
COMMIT = re.compile(r"[a-f0-9]{40}")


def stage_from_workflow(env):
    if any(env.get(k) != v for k, v in WRITER_ID.items()):
        raise Unavailable()
    commit, token = env.get("GITHUB_SHA"), env.get("GH_TOKEN")
    if (type(commit) is not str or not COMMIT.fullmatch(commit)
            or type(token) is not str or not re.fullmatch(r"[A-Za-z0-9_-]{1,1024}", token)):
        raise Unavailable()
    # A separate pinned Render identity supplies only read-only bundle bytes and a fresh manifest.
    current = _captured_snapshot(*_open_verified_session(
        env, capture=True, job_identity=WRITER_ID, audience=AUDIENCE,
    ))
    candidate = LibraryCandidate(GitHub(token, commit), commit, open_review=False)
    release = DraftLibraryRelease(token, commit)

    def fresh():
        # No optional asset mutation if the approved source ref has moved.
        candidate.assert_current_main()
        return current()

    initial = _manifest(fresh)
    expected_names = frozenset(initial[1])
    if not expected_names:
        raise Unavailable()

    def same_revision():
        snapshot = fresh()
        if snapshot[0]["revision"] != initial[0] or snapshot[1]["revision"] != initial[0]:
            raise Unavailable()
        return snapshot

    # Before the base tag has been explicitly made public, canonical docs links
    # cannot resolve. Do not stage them, and never promote the release in this job.
    if release.prepare(create=len(expected_names) <= DRAFT_MAX_FILES, expected_names=expected_names):
        confirmed = confirm_private_draft_assets(release, same_revision)
        if confirmed != initial[1]:
            raise Unavailable()
        return "draft", release.release_id(), len(confirmed)

    staged = stage_moderated_library(release=release, read_moderated_stems=candidate.read_moderated_stems,
                                     stage_candidate=candidate.stage, upload=False, read_current_snapshot=same_revision)
    return "candidate", staged, len(expected_names)


def main(env):
    try:
        mode, staged, count = stage_from_workflow(env)
        if (type(count) is not int or count <= 0 or mode not in ("draft", "candidate")
                or (mode == "draft" and (type(staged) is not int or staged <= 0))
                or (mode == "candidate" and staged is not None
                    and (type(staged) is not str or not COMMIT.fullmatch(staged)))):
            raise Unavailable()
    except Exception:
        raise SystemExit("Library candidate unavailable. No main update or review was submitted; any uploaded asset must be checked separately.") from None
    if mode == "draft":
        print(f"Verified {count} exact files in nonpublic library draft {staged}. Review it before publishing; no docs candidate staged.")
    elif staged is None:
        print("No candidate change. No review was opened.")
    else:
        print(f"Library candidate staged on {BRANCH}: {staged}. Open an ordinary review to publish docs.")


if __name__ == "__main__":
    main(os.environ)
