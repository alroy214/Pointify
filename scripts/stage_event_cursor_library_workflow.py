"""Stage only the exact public Pointify gallery snapshot for an authentic App wake."""
import os
import re

from library_release_assets import valid_github_job_bearer
from publish_github_gallery import GitHub
from refresh_managed_public_cursor_library import (
    ManagedPublicCandidate, ManagedPublicRelease, refresh_existing_public_library,
)
from stage_cursor_library_publication_workflow import COMMIT, WriterUnavailable
from verify_public_cursor_library_workflow import _EXPECTED, _open_verified_session

WORKFLOW_REF = "alroy214/Pointify/.github/workflows/community-cursor-library-event.yml@refs/heads/main"
AUDIENCE = "urn:pointify:render:preview:gallery-library-event-writer:v1"
EVENT_IDENTITY = _EXPECTED | {
    "GITHUB_WORKFLOW_REF": WORKFLOW_REF,
    "GITHUB_REPOSITORY_OWNER_ID": "31711733",
    "GITHUB_ACTOR": "pointify-gallery-events[bot]",
    "GITHUB_ACTOR_ID": "371642217",
    "GITHUB_TRIGGERING_ACTOR": "pointify-gallery-events[bot]",
    "GITHUB_RUN_ATTEMPT": "1",
}


def stage_event(env):
    if any(env.get(name) != value for name, value in EVENT_IDENTITY.items()):
        raise WriterUnavailable("writer-identity")
    wake = env.get("POINTIFY_LIBRARY_WAKE")
    if type(wake) is not str or not re.fullmatch(r"[a-f0-9]{64}", wake):
        raise WriterUnavailable("writer-identity")
    commit, token = env.get("GITHUB_SHA"), env.get("GH_TOKEN")
    if type(commit) is not str or not COMMIT.fullmatch(commit):
        raise WriterUnavailable("writer-source-ref")
    if not valid_github_job_bearer(token):
        raise WriterUnavailable("github-token-format")

    phase = "oidc-request"

    def note(value):
        nonlocal phase
        phase = value

    try:
        # The wake is never a selector or source of publication authorization.
        captured, fresh = _open_verified_session(
            env, capture=True, job_identity=EVENT_IDENTITY, audience=AUDIENCE,
            note=note, defer_initial_refresh=True,
        )
        note("github-public-refresh")
        candidate = ManagedPublicCandidate(GitHub(token, commit), commit, open_review=False)
        return refresh_existing_public_library(
            captured, assert_fresh=fresh, candidate=candidate, release=ManagedPublicRelease(token), note=note,
        )
    except WriterUnavailable:
        raise
    except Exception:
        raise WriterUnavailable(phase) from None


def main():
    try:
        candidate, count = stage_event(os.environ)
        if (type(count) is not int or count < 0 or
                (candidate is not None and (type(candidate) is not str or not COMMIT.fullmatch(candidate)))):
            raise WriterUnavailable("github-refresh-candidate-stage")
    except WriterUnavailable as error:
        raise SystemExit(f"Pointify event refresh stopped ({error.phase}); no main update was attempted.") from None
    if candidate is not None:
        print(f"Staged a public gallery candidate ({count} files).")
    else:
        print(f"Public gallery candidates already current ({count} files).")


if __name__ == "__main__":
    main()
