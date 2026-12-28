"""Protected main-only writer: exact public asset pairs and moderated library candidate."""
import json
import os
import re

from github_cursor_library_candidate import BRANCH, LibraryCandidate
from library_release_assets import HEX, STEM, Unavailable, _manifest, valid_github_job_bearer
from managed_cursor_library_draft import DRAFT_MAX_FILES, DraftLibraryRelease, confirm_private_draft_assets
from refresh_managed_public_cursor_library import ManagedPublicCandidate, ManagedPublicRelease, refresh_existing_public_library
from publish_github_gallery import GitHub
from selective_public_library_recovery import SelectivePublicCandidate, recover_exact_selected_public_library
from selected_regular_library_client import OPAQUE, SELECTED_DIAGNOSTICS, open_selected_session, request_for
from stage_moderated_cursor_library import stage_moderated_library
from verify_public_cursor_library_workflow import (
    BUNDLE_DIAGNOSTICS, FRESH_DIAGNOSTICS, _EXPECTED, _captured_snapshot, _open_verified_session,
)

WORKFLOW_REF = "alroy214/Pointify/.github/workflows/community-cursor-library-publish.yml@refs/heads/main"
AUDIENCE = "urn:pointify:render:preview:gallery-library-writer:v1"
WRITER_ID = _EXPECTED | {"GITHUB_WORKFLOW_REF": WORKFLOW_REF, "GITHUB_ACTOR_ID": "31711733",
                         "GITHUB_TRIGGERING_ACTOR": "alroy214"}
COMMIT = re.compile(r"[a-f0-9]{40}")


_PHASES = frozenset({
    "writer-identity", "writer-source-ref", "github-token-format", "oidc-request", "render-bundle-proof",
    "render-manifest-freshness", "github-main-read", "complete-source-proof", "github-release-inventory",
    "github-refresh-bundle", "github-refresh-typed-event-index", "github-refresh-baseline",
    "github-refresh-release-inventory",
    "github-refresh-stale-unledgered", "github-refresh-eligibility", "github-refresh-candidate-preflight",
    "github-refresh-public-assets", "github-refresh-candidate-stage",
    "github-legacy-recovery-preflight", "github-legacy-recovery-create-only", "github-legacy-recovery-stage",
    "github-private-draft-files", "github-docs-candidate", "github-public-refresh", "github-selective-recovery", "render-selected-proof", "unexpected",
}) | FRESH_DIAGNOSTICS | BUNDLE_DIAGNOSTICS | SELECTED_DIAGNOSTICS


class WriterUnavailable(Unavailable):
    def __init__(self, phase):
        self.phase = phase if phase in _PHASES else "unexpected"
        super().__init__(self.phase)


def _reviewed_selection(env, commit, operation, wake):
    raw = env.get("POINTIFY_LIBRARY_REVIEWED_SELECTION", "")
    reviewed = env.get("POINTIFY_LIBRARY_REVIEWED_SHA", "")
    alias = env.get("POINTIFY_LIBRARY_REVIEWED_CREATOR", "")
    if operation not in ("recover-selected", "recover-legacy-reviewed-two"):
        if raw or reviewed or alias:
            raise WriterUnavailable("writer-identity")
        return None
    if (wake or reviewed != commit or env.get("GITHUB_WORKFLOW_SHA") != commit
            or env.get("GITHUB_RUN_ATTEMPT") != "1" or type(raw) is not str
            or type(alias) is not str or OPAQUE.fullmatch(alias) is None
            or not 1 <= len(raw) <= 1024):
        raise WriterUnavailable("writer-identity")

    def unique(pairs):
        result = dict(pairs)
        if len(result) != len(pairs):
            raise ValueError()
        return result

    try:
        parsed = json.loads(raw, object_pairs_hook=unique)
        if (type(parsed) is not dict or not 1 <= len(parsed) <= 4
                or json.dumps(parsed, sort_keys=True, separators=(",", ":")) != raw):
            raise ValueError()
        if any(type(stem) is not str or not STEM.fullmatch(stem) or type(pair) is not list
               or len(pair) != 3 or any(type(digest) is not str or not HEX.fullmatch(digest) for digest in pair[:2])
               or type(pair[2]) is not str or OPAQUE.fullmatch(pair[2]) is None
               for stem, pair in parsed.items()):
            raise ValueError()
        mapping = {stem: tuple(pair) for stem, pair in parsed.items()}
        request_for(alias, mapping)
    except (Unavailable, TypeError, ValueError):
        raise WriterUnavailable("writer-identity") from None
    return alias, mapping


def _expert_attribution_for_run(env, commit, operation, wake):
    # Configuration is supplied only by the existing protected owner job.
    # Never infer it from the operation or a dispatch input. Other valid runs
    # retain the established v1 behavior; the exact enrolled run cannot fall back.
    source = env.get("POINTIFY_LIBRARY_EXPERT_ATTRIBUTION_V2", "")
    run = env.get("POINTIFY_LIBRARY_EXPERT_ATTRIBUTION_RUN", "")
    if not source and not run:
        return False
    if (type(source) is not str or not COMMIT.fullmatch(source)
            or type(run) is not str or re.fullmatch(r"[1-9][0-9]{0,18}", run) is None):
        raise WriterUnavailable("writer-identity")
    if env.get("GITHUB_RUN_ID") != run:
        return False
    if (operation != "refresh-public" or wake or source != commit
            or env.get("GITHUB_WORKFLOW_SHA") != commit or env.get("GITHUB_ACTOR") != "alroy214"
            or env.get("GITHUB_RUN_ATTEMPT") != "1"):
        raise WriterUnavailable("writer-identity")
    return True


def stage_from_workflow(env):
    if any(env.get(k) != v for k, v in WRITER_ID.items()):
        raise WriterUnavailable("writer-identity")
    commit, token = env.get("GITHUB_SHA"), env.get("GH_TOKEN")
    if type(commit) is not str or not COMMIT.fullmatch(commit):
        raise WriterUnavailable("writer-source-ref")
    if not valid_github_job_bearer(token):
        raise WriterUnavailable("github-token-format")

    operation = env.get("POINTIFY_LIBRARY_OPERATION") or "stage"
    wake = env.get("POINTIFY_LIBRARY_WAKE", "")
    if operation not in ("stage", "refresh-public", "recover-selected", "recover-legacy-reviewed-two") or (wake and (
            type(wake) is not str or re.fullmatch(r"[a-f0-9]{64}", wake) is None)):
        raise WriterUnavailable("writer-identity")

    if operation != "recover-legacy-reviewed-two" and (env.get("POINTIFY_LIBRARY_REVIEWED_REVISION")
            or env.get("POINTIFY_LIBRARY_REVIEWED_LEGACY_LIFT")):
        raise WriterUnavailable("writer-identity")
    expert_v2 = _expert_attribution_for_run(env, commit, operation, wake)
    selected = _reviewed_selection(env, commit, operation, wake)
    phase = "oidc-request"

    def note(value):
        nonlocal phase
        phase = value if value in _PHASES else "unexpected"

    try:
        if operation == "recover-legacy-reviewed-two":
            from recover_exact_legacy_two_workflow import run_from_workflow
            note("github-legacy-recovery-preflight")
            return run_from_workflow(env, commit=commit, selected=selected, writer_identity=WRITER_ID,
                                     audience=AUDIENCE, token=token, note=note)
        if operation == "recover-selected":
            alias, mapping = selected
            proof, read = open_selected_session(env, alias=alias, selected=mapping,
                                                job_identity=WRITER_ID, audience=AUDIENCE, note=note)
            note("github-selective-recovery")
            candidate = SelectivePublicCandidate(GitHub(token, commit), commit)
            result, count = recover_exact_selected_public_library(
                proof, alias=alias, selected=mapping, read_current_proof=read,
                candidate=candidate, release=ManagedPublicRelease(token),
            )
            return "selective", result, count
        # Separately pinned Render identity supplies only read-only bytes and fresh proof.
        captured, assert_fresh = _open_verified_session(
            env, capture=True, job_identity=WRITER_ID, audience=AUDIENCE, note=note,
            defer_initial_refresh=True, **({"expert_attribution": True} if expert_v2 else {}),
        )
        if operation == "refresh-public":
            # A dispatch merely wakes this existing owner-protected job. All
            # eligibility comes from the independently verified full projection.
            note("github-public-refresh")
            candidate = ManagedPublicCandidate(GitHub(token, commit), commit, open_review=False)
            extras = {}
            if expert_v2:
                regular, expert, assets, proof, commitment = captured
                captured = (regular, expert, assets)
                extras["expert_attribution"] = (proof, commitment)
            result, count = refresh_existing_public_library(
                captured, assert_fresh=assert_fresh, candidate=candidate, release=ManagedPublicRelease(token), note=note,
                **extras,
            )
            return "refresh", result, count

        current = _captured_snapshot(captured, assert_fresh)
        note("github-main-read")
        candidate = LibraryCandidate(GitHub(token, commit), commit, open_review=False)
        release = DraftLibraryRelease(token, commit)

        def fresh():
            previous = phase
            note("github-main-read")
            candidate.assert_current_main()
            note("render-manifest-freshness")
            snapshot = current()
            note(previous)
            return snapshot

        note("complete-source-proof")
        candidate.assert_current_main()
        initial = _manifest(lambda: captured)
        expected_names = frozenset(initial[1])
        if not expected_names:
            raise Unavailable()

        def same_revision():
            snapshot = fresh()
            if snapshot[0]["revision"] != initial[0] or snapshot[1]["revision"] != initial[0]:
                raise WriterUnavailable("render-manifest-freshness")
            return snapshot

        # Draft URLs are unavailable to guests. Never promote or stage docs in draft mode.
        note("github-release-inventory")
        if release.prepare(create=len(expected_names) <= DRAFT_MAX_FILES, expected_names=expected_names):
            note("github-private-draft-files")
            confirmed = confirm_private_draft_assets(release, same_revision, captured_snapshot=lambda: captured)
            if confirmed != initial[1]:
                raise Unavailable()
            return "draft", release.release_id(), len(confirmed)

        note("github-docs-candidate")
        staged = stage_moderated_library(release=release, read_moderated_stems=candidate.read_moderated_stems,
                                         stage_candidate=candidate.stage, upload=False, read_current_snapshot=same_revision,
                                         captured_snapshot=lambda: captured)
        return "candidate", staged, len(expected_names)
    except WriterUnavailable:
        raise
    except Exception:
        raise WriterUnavailable(phase) from None


def main(env):
    try:
        mode, staged, count = stage_from_workflow(env)
        if (type(count) is not int or count < 0 or mode not in ("draft", "candidate", "refresh", "selective", "legacy-two")
                or (mode not in ("refresh", "selective") and count == 0)
                or (mode == "legacy-two" and (count != 2 or staged is None))
                or (mode == "draft" and (type(staged) is not int or staged <= 0))
                or (mode in ("candidate", "refresh", "selective", "legacy-two") and staged is not None
                    and (type(staged) is not str or not COMMIT.fullmatch(staged)))):
            raise Unavailable()
    except Exception as error:
        phase = error.phase if isinstance(error, WriterUnavailable) and error.phase in _PHASES else "unexpected"
        if (env.get("POINTIFY_LIBRARY_OPERATION") or "stage") in ("refresh-public", "recover-selected", "recover-legacy-reviewed-two"):
            raise SystemExit(f"Library refresh stopped ({phase}). Main was not modified; "
                             "check the fixed public release for any completed scoped asset operations.") from None
        raise SystemExit(f"Library candidate unavailable ({phase}). No main update or review was submitted; "
                         "any uploaded draft asset must be checked separately.") from None
    if mode == "draft":
        print(f"Verified {count} exact files in nonpublic library draft {staged}. Review it before publishing; no docs candidate staged.")
    elif staged is None:
        print("No candidate change. No review was opened.")
    elif mode == "selective":
        print(f"Selective library candidate staged for exact main {env['GITHUB_SHA']}: {staged}. "
              f"Created {count} exact missing assets. Open an ordinary review to publish docs.")
    elif mode == "legacy-two":
        print(f"Exact two-legacy candidate staged for reviewed main {env['GITHUB_SHA']}: {staged}. "
              "Created two missing assets; retained the existing exact pair. Open an ordinary review to publish docs.")
    elif mode == "refresh":
        print(f"Library refresh candidate staged for exact main {env['GITHUB_SHA']}: {staged}. Open an ordinary review to publish docs.")
    else:
        print(f"Library candidate staged on {BRANCH}: {staged}. Open an ordinary review to publish docs.")


if __name__ == "__main__":
    main(os.environ)
