"""Unwired, default-off plan for a normal PR of an exact staged Regular event.

No credentials, network, repository writes, endorsements, dispatch or merge calls.
A future protected adapter must obtain observations from GitHub, never event input.
A successful plan is not a PR, auto-merge, merged content, or public receipt.
Run: python3 scripts/plan_typed_event_review_pr.py (pure synthetic fixtures).
"""
from dataclasses import dataclass, replace
import re

REPO = "alroy214/Pointify"
ACTOR_ID = "371642217"
ACTOR = "pointify-gallery-events[bot]"
WORKFLOW = REPO + "/.github/workflows/community-cursor-library-event.yml@refs/heads/main"
LIBRARY = "docs/community-cursor-library"
EVENT_LEDGER = "docs/community-cursor-event-index.json"
IDENTITY = {"GITHUB_REPOSITORY": REPO, "GITHUB_REF": "refs/heads/main",
    "GITHUB_EVENT_NAME": "workflow_dispatch", "GITHUB_WORKFLOW_REF": WORKFLOW,
    "GITHUB_REPOSITORY_OWNER_ID": "31711733", "GITHUB_ACTOR": ACTOR,
    "GITHUB_ACTOR_ID": ACTOR_ID, "GITHUB_TRIGGERING_ACTOR": ACTOR,
    "GITHUB_RUN_ATTEMPT": "1"}
BRIDGE_ALIAS = "ad0ba6aab6c0b3c0ce02e5294a93dab8"


def need(condition):
    if not condition:
        raise ValueError("event-review-unavailable")


def matches(value, pattern):
    return type(value) is str and re.fullmatch(pattern, value) is not None


@dataclass(frozen=True)
class Candidate:
    run_id: str
    source_sha: str
    commit: str
    branch: str
    paths: frozenset


def bind_candidate(env, wire, record, stage_result, *, enabled=False):
    """Only trusted same-process #751 plan.record + stage result, not public input.

    Future wiring must pass both after stage_one_current succeeds, and independently
    verify the full actual diff/digests and still-current source before any PR call.
    The stage result currently returns a commit only; this contract is deliberately
    not mounted until that trusted binding and freshness proof are implemented.
    """
    need(enabled is True and all(env.get(k) == v for k, v in IDENTITY.items()))
    source, run = env.get("GITHUB_SHA"), env.get("GITHUB_RUN_ID")
    need(matches(source, r"[a-f0-9]{40}") and env.get("GITHUB_WORKFLOW_SHA") == source
         and matches(run, r"[1-9][0-9]{0,19}"))
    need(type(stage_result) is tuple and len(stage_result) == 2 and stage_result[1] == "staged-review")
    commit = stage_result[0]
    need(matches(commit, r"[a-f0-9]{40}") and commit != source)
    need(type(wire) is dict and set(wire) == {"creatorAlias", "publicationId", "event"})
    alias = wire["creatorAlias"]
    need(matches(alias, r"[a-f0-9]{32}") and matches(wire["publicationId"], r"[a-f0-9]{32}"))
    event = wire["event"]
    need(type(event) is dict and set(event) == {"schema", "kind", "wake", "revision", "fence", "visibility", "commitment"}
         and type(event["schema"]) is int and event["schema"] == 2 and event["kind"] == "regular"
         and event["visibility"] == "current" and type(event["revision"]) is int and event["revision"] > 0
         and all(matches(event[k], r"[a-f0-9]{64}") for k in ("wake", "fence", "commitment")))
    need(type(record) is dict and set(record) == {"wire", "stem", "pngSha256", "profileSha256", "creatorPath"}
         and record["wire"] == wire and matches(record["stem"], r"cursor-[a-f0-9]{64}")
         and matches(record["pngSha256"], r"[a-f0-9]{64}") and matches(record["profileSha256"], r"[a-f0-9]{64}"))
    handle = "pixel_otter_0260" if alias == BRIDGE_ALIAS else "creator_" + alias
    creator = f"{LIBRARY}/creators/{handle}/README.md"
    need(record["creatorPath"] == creator)
    paths = frozenset((EVENT_LEDGER, f"{LIBRARY}/README.md", f"{LIBRARY}/asset-index.json",
        f"{LIBRARY}/cursors/{record['stem']}.md", creator))
    return Candidate(run, source, commit, "automation/community-typed-event-" + source + "-" + event["wake"], paths)


@dataclass(frozen=True)
class BranchProof:
    # Trusted fresh GitHub responses and independently matched staged receipt.
    repo: str
    base_sha: str
    head_ref: str
    head_sha: str
    parent_shas: tuple
    changed_paths: frozenset
    staged_run_id: str
    receipt_current: bool
    diff_verified: bool


def assert_branch(binding, proof):
    need(type(binding) is Candidate and type(proof) is BranchProof)
    need(proof.repo == REPO and proof.base_sha == binding.source_sha and proof.head_ref == binding.branch
         and proof.head_sha == binding.commit and proof.parent_shas == (binding.source_sha,)
         and type(proof.changed_paths) is frozenset and proof.changed_paths == binding.paths
         and proof.staged_run_id == binding.run_id and proof.receipt_current is True
         and proof.diff_verified is True)


@dataclass(frozen=True)
class AppProof:
    # From independently authenticated selected-repository App session, never token text or event payload.
    actor_id: str
    repositories: tuple
    pull_requests_write: bool
    viewer_can_enable_auto_merge: bool
    auto_merge_capability_verified: bool


def assert_app(app):
    need(type(app) is AppProof and app.actor_id == ACTOR_ID and app.repositories == (REPO,)
         and app.pull_requests_write is True)


def plan_review(binding, branch, app, *, existing_open_reviews, enabled=False):
    """Return only a fixed exact normal PR payload; no approval, no API call.

    Unknown or duplicate open review is reconciled by caller; never create another.
    Re-read branch and candidate receipt immediately before any future operation.
    """
    need(enabled is True)
    assert_branch(binding, branch)
    assert_app(app)
    need(type(existing_open_reviews) is int and existing_open_reviews == 0)
    return {"head": binding.branch, "base": "main", "draft": False,
            "title": "Stage one verified Regular community cursor",
            "body": "Generated gallery files only. Normal required review and checks apply."}


@dataclass(frozen=True)
class PullProof:
    node_id: str
    number: int
    repo: str
    base_ref: str
    head_repo: str
    head_ref: str
    head_sha: str
    state: str
    draft: bool
    existing_auto_merge: bool
    normal_requirements_pending: bool
    squash_allowed: bool


def plan_normal_auto_merge(binding, branch, app, pull, *, enabled=False):
    """Plan one normal enablePullRequestAutoMerge input; no direct merge fallback.

    Existing App permissions cannot be assumed to authorize this GraphQL mutation.
    GitHub documents viewerCanEnableAutoMerge and expectedHeadOid but not a granular
    App mutation permission. Require separately proven capability before returning
    an intent; a missing/denied capability leaves the PR for ordinary review.
    Normal branch protections remain unchanged. An expected head guards enabling,
    not hypothetical future authorized pushes; the existing typed writer is create-only.
    No mutation is executed here. Never use a broader token if denied.
    """
    need(enabled is True)
    assert_branch(binding, branch)
    assert_app(app)
    need(type(pull) is PullProof and matches(pull.node_id, r"[A-Za-z0-9_=-]{1,128}")
         and type(pull.number) is int and pull.number > 0 and pull.repo == REPO and pull.base_ref == "main"
         and pull.head_repo == REPO and pull.head_ref == binding.branch and pull.head_sha == binding.commit
         and pull.state == "OPEN" and pull.draft is False)
    if (pull.existing_auto_merge is not False or pull.normal_requirements_pending is not True
            or pull.squash_allowed is not True or app.viewer_can_enable_auto_merge is not True
            or app.auto_merge_capability_verified is not True):
        return None  # no implicit merge when already eligible, no capability, or duplicate enable
    return {"pullRequestId": pull.node_id, "expectedHeadOid": binding.commit,
            "mergeMethod": "SQUASH"}


if __name__ == "__main__":
    import unittest

    class Synthetic(unittest.TestCase):
        def setUp(self):
            self.env = IDENTITY | {"GITHUB_SHA": "a"*40, "GITHUB_WORKFLOW_SHA": "a"*40, "GITHUB_RUN_ID": "123"}
            self.wire = {"creatorAlias": "b"*32, "publicationId": "c"*32,
                "event": {"schema": 2, "kind": "regular", "wake": "d"*64, "revision": 1,
                          "fence": "e"*64, "visibility": "current", "commitment": "f"*64}}
            self.record = {"wire": self.wire, "stem": "cursor-"+"a"*64, "pngSha256": "b"*64,
                           "profileSha256": "c"*64, "creatorPath": LIBRARY+"/creators/creator_"+"b"*32+"/README.md"}
            self.result = ("f"*40, "staged-review")
            self.binding = bind_candidate(self.env, self.wire, self.record, self.result, enabled=True)
            self.branch = BranchProof(REPO, "a"*40, self.binding.branch, "f"*40, ("a"*40,),
                self.binding.paths, "123", True, True)
            self.app = AppProof(ACTOR_ID, (REPO,), True, True, True)
            self.pull = PullProof("PR_fixture", 123, REPO, "main", REPO, self.binding.branch,
                                  self.binding.commit, "OPEN", False, False, True, True)

        def test_default_off_and_wrong_event_authority(self):
            with self.assertRaises(ValueError):
                bind_candidate(self.env, self.wire, self.record, self.result)
            for field, wrong in (("GITHUB_ACTOR_ID", "0"), ("GITHUB_RUN_ATTEMPT", "2"),
                                 ("GITHUB_WORKFLOW_SHA", "c"*40), ("GITHUB_RUN_ID", "0")):
                with self.subTest(field=field), self.assertRaises(ValueError):
                    bind_candidate(self.env | {field: wrong}, self.wire, self.record, self.result, enabled=True)
            with self.assertRaises(ValueError):
                bind_candidate(self.env, self.wire, self.record, (None, "duplicate"), enabled=True)

        def test_exact_normal_review_and_no_duplicate(self):
            payload = plan_review(self.binding, self.branch, self.app, existing_open_reviews=0, enabled=True)
            self.assertEqual((payload["head"], payload["base"], payload["draft"]), (self.binding.branch, "main", False))
            for count in (1, 2, None, False):
                with self.assertRaises(ValueError):
                    plan_review(self.binding, self.branch, self.app, existing_open_reviews=count, enabled=True)

        def test_stale_and_unrelated_branch_proofs_fail(self):
            for change in ({"base_sha":"b"*40}, {"head_ref":"main"}, {"head_sha":"b"*40},
                           {"parent_shas":()}, {"changed_paths":self.binding.paths|{"app/build.gradle.kts"}},
                           {"staged_run_id":"124"}, {"receipt_current":False}, {"diff_verified":False}):
                with self.subTest(change=change), self.assertRaises(ValueError):
                    plan_review(self.binding, replace(self.branch, **change), self.app, existing_open_reviews=0, enabled=True)

        def test_exact_auto_merge_intent_only(self):
            self.assertEqual(plan_normal_auto_merge(self.binding, self.branch, self.app, self.pull, enabled=True),
                {"pullRequestId":"PR_fixture", "expectedHeadOid":"f"*40, "mergeMethod":"SQUASH"})
            with self.assertRaises(ValueError):
                plan_normal_auto_merge(self.binding, self.branch, self.app, self.pull)
            for change in ({"head_sha":"b"*40}, {"head_repo":"other/repo"}, {"base_ref":"other"}, {"draft":True}):
                with self.assertRaises(ValueError):
                    plan_normal_auto_merge(self.binding, self.branch, self.app, replace(self.pull, **change), enabled=True)

        def test_permission_or_readiness_missing_never_falls_back(self):
            for change in ({"viewer_can_enable_auto_merge":False}, {"auto_merge_capability_verified":False}):
                self.assertIsNone(plan_normal_auto_merge(self.binding, self.branch, replace(self.app, **change), self.pull, enabled=True))
            for change in ({"actor_id":"wrong"}, {"repositories":(REPO,"other/repo")}, {"pull_requests_write":False}):
                with self.assertRaises(ValueError):
                    plan_normal_auto_merge(self.binding, self.branch, replace(self.app, **change), self.pull, enabled=True)
            for change in ({"existing_auto_merge":True}, {"normal_requirements_pending":False}, {"squash_allowed":False}):
                self.assertIsNone(plan_normal_auto_merge(self.binding, self.branch, self.app, replace(self.pull, **change), enabled=True))

    unittest.main()
