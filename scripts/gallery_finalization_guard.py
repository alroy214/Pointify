"""Inert Stage 5 eligibility guard for one typed Regular publication.

No network, token minting, merge call, workflow or activation. A future trusted
adapter must independently obtain/authenticate EVERY observation (including the
owner grant and actual native branch rules); never parse these observations from
an event payload or PR body. A result is an intent, not a publication or grant.

The current Main rules do not require strict status checks. A head-SHA-only
merge cannot protect against a concurrent base advance. HOLD until an approved
native strict up-to-date gate with no bypass exists and an independent required
check is attested at this exact head. No direct push or Pages rebuild: the
public gallery is Main's docs plus the existing fixed release assets.
"""
from dataclasses import dataclass
from hashlib import sha256
import re

import stage_typed_regular_candidate as writer

REPOSITORY_ID = 1485379041
ACTOR_ID = 371642217
ACTOR = "pointify-gallery-events[bot]"
REVIEW_CHECK = "pointify-gallery-exact-finalization"
# A separately approved, authenticated owner grant would be required to wire
# this scope into a trusted adapter. Merely supplying a dict cannot grant it.
SCOPE = (REPOSITORY_ID, "main", "typed-regular-create-only", "normal-pr-only")


@dataclass(frozen=True)
class MergeIntent:
    number: int
    head: str
    expected_base: str
    method: str = "merge"


class Hold(ValueError):
    """Fixed reason only; never include receipt contents/credentials."""


def need(ok, reason):
    if not ok:
        raise Hold(reason)


def positive(value):
    return type(value) is int and value > 0


def digest(value):
    return type(value) is str and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def sha(value):
    return type(value) is str and re.fullmatch(r"[a-f0-9]{40}", value) is not None


def inventory_ok(inventory):
    return (type(inventory) is dict and len(inventory) <= writer.MAX_FILES * 2
            and all(type(name) is str and type(row) is tuple and len(row) == 3
                    and positive(row[0]) and positive(row[1]) and digest(row[2])
                    for name, row in inventory.items())
            and len({row[0] for row in inventory.values()}) == len(inventory))


def eligible_for_normal_merge(*, owner_scope=None, env, raw, receipt, fresh_receipt,
                              stage, base_context, fresh_base_context,
                              before_inventory, observed_inventory, release_id,
                              pr, head_parents, current_base, changed_files,
                              diff_complete, native_gate, check_runs):
    """Recompute exactly one staged create from independently read evidence.

    stage is the authenticated same-run result, including the protected review
    response number, staging head and exact original release ID.
    pr is normalized independent GitHub GET evidence, not HTML/body claims.
    changed_files maps all paths to (added|modified, git_mode, full head text),
    based on an exhaustive base..head diff plus immutable head blob reads.
    native_gate/check_runs are normalized *actual* GitHub policy and check-run
    evidence. The adapter must establish strict required checks, no bypass for
    the merging identity, exact check integration and success on this head;
    cannot substitute an ordinary clean mergeability response for that gate.
    """
    need(owner_scope == SCOPE, "activation-approval-required")
    need(all(env.get(k) == v for k, v in writer.EVENT_IDENTITY.items()), "run-identity")
    need(env.get(writer.WRITE_FLAG) == env.get(writer.REVIEW_FLAG) == "1"
         and not env.get("POINTIFY_LIBRARY_WAKE")
         and env.get("POINTIFY_LIBRARY_EVENT") == raw, "event-identity")
    base = env.get("GITHUB_SHA")
    run = env.get("GITHUB_RUN_ID")
    need(sha(base) and env.get("GITHUB_WORKFLOW_SHA") == base and
         type(run) is str and re.fullmatch(r"[1-9][0-9]{0,19}", run), "run-source")
    need(type(stage) is dict and set(stage) == {"state", "source", "head", "number", "run", "raw", "release"}
         and stage["state"] == "staged-review" and stage["source"] == base
         and sha(stage["head"]) and stage["head"] != base and positive(stage["number"])
         and stage["run"] == run and stage["raw"] == raw and positive(release_id)
         and type(stage["release"]) is int and stage["release"] == release_id, "stage-result")
    head, number = stage["head"], stage["number"]
    need(current_base == base and head_parents == (base,), "base-drift-or-parent")
    need(type(receipt) is tuple and len(receipt) == 3 and receipt == fresh_receipt
         and base_context == fresh_base_context, "stale-receipt-or-context")
    need(inventory_ok(before_inventory) and inventory_ok(observed_inventory), "release-inventory")
    try:
        plan = writer.plan_create(raw, receipt, base_context, before_inventory, release_id)
        event = writer.decode_typed_event(raw)
        need(not plan.duplicate and len(plan.payloads) == 2, "duplicate-or-not-create")
        new_rows = {}
        for name, payload in plan.payloads.items():
            need(name not in before_inventory and name in observed_inventory, "pair-missing-or-reused")
            row = observed_inventory[name]
            need(row[1:] == (len(payload), sha256(payload).hexdigest()), "pair-digest")
            new_rows[name] = row
        need(observed_inventory == before_inventory | new_rows, "release-inventory-drift")
        expected = dict(plan.files)
        expected[writer.LEDGER] = writer._ledger_text(release_id, plan.asset_ledger | new_rows)
        index, pages, creators, asset_body, event_body = base_context
        old = {f"{writer.LIBRARY_DIR}/cursors/{stem}.md": body for stem, body in pages.items()}
        old.update(creators)
        old.update({writer.INDEX: index, writer.LEDGER: asset_body})
        if event_body is not None:
            old[writer.EVENT_LEDGER] = event_body
        delta = {path: ("modified" if path in old else "added", "100644", text)
                 for path, text in expected.items() if old.get(path) != text}
        # Exactly the one marker, index, creator and two ledgers; no deletion,
        # rename, code/workflow change, other cursor or other creator edits.
        allowed = {writer.INDEX, writer.LEDGER, writer.EVENT_LEDGER, plan.record["creatorPath"],
                   f"{writer.LIBRARY_DIR}/cursors/{plan.record['stem']}.md"}
        need(delta.keys() == allowed, "unexpected-planned-paths")
        branch = "automation/community-typed-event-" + base + "-" + event["event"]["wake"]
    except Hold:
        raise
    except Exception:
        raise Hold("receipt-or-plan-invalid") from None
    need(diff_complete is True and changed_files == delta, "candidate-diff-or-blob")
    # Exact ordinary PR, repository, creator, branch, commit and base. Do not
    # adopt existing/merged/closed/draft PRs or accept fallback actor.
    expected_pr = {"number": number, "state": "open", "draft": False, "merged": False,
                   "author_id": ACTOR_ID, "author": ACTOR, "head_repo": REPOSITORY_ID,
                   "base_repo": REPOSITORY_ID, "head_ref": branch, "base_ref": "main",
                   "head_sha": head, "base_sha": base, "mergeable": True,
                   "mergeable_state": "clean", "changed_count": len(delta)}
    need(type(pr) is dict and pr == expected_pr and
         all(pr[k] is expected_pr[k] for k in ("draft", "merged", "mergeable"))
         and all(type(pr[k]) is int for k in ("number", "author_id", "head_repo", "base_repo", "changed_count")),
         "ordinary-pr-readback")
    # Native strict merge gate handles base race atomically; without it a
    # successful GET cannot guarantee the current base at normal merge time.
    need(type(native_gate) is dict and set(native_gate) == {"repository_id", "base_ref", "base_sha",
         "active", "require_pr", "strict", "bypass_actors", "required_checks"}
         and type(native_gate["repository_id"]) is int and native_gate["repository_id"] == REPOSITORY_ID
         and native_gate["base_ref"] == "main" and native_gate["base_sha"] == base
         and all(native_gate[k] is True for k in ("active", "require_pr", "strict"))
         and native_gate["bypass_actors"] == (), "native-atomic-base-gate-required")
    required = native_gate["required_checks"]
    need(type(required) is dict and REVIEW_CHECK in required and
         all(type(name) is str and positive(app_id) for name, app_id in required.items())
         and type(check_runs) is dict and check_runs.keys() == required.keys(), "independent-required-checks")
    for name, app_id in required.items():
        need(check_runs[name] == (app_id, head, "success") and
             type(check_runs[name][0]) is int, "required-check-not-exact-green")
    return MergeIntent(number, head, base)


def self_test():
    """Synthetic regression only, uses the existing authenticated-receipt fixture."""
    from copy import deepcopy
    from test_plan_typed_regular_gallery_event import TypedEventPlanTest

    fixture = TypedEventPlanTest()
    fixture.setUp()
    raw, receipt = fixture.raw, fixture.receipt
    base, head, run, number, release = "a" * 40, "b" * 40, "123", 42, 17
    index = "# Library\n\n## Regular\n\nNo cursors listed in this category yet.\n\n## Expert\n\nKeep expert bytes.\n"
    context = (index, {}, {}, writer._ledger_text(release, {}), None)
    before = {}
    plan = writer.plan_create(raw, receipt, context, before, release)
    observed = {name: (i, len(data), sha256(data).hexdigest())
                for i, (name, data) in enumerate(sorted(plan.payloads.items()), 1)}
    changed = dict(plan.files)
    changed[writer.LEDGER] = writer._ledger_text(release, observed)
    changed = {p: ("modified" if p in (writer.INDEX, writer.LEDGER) else "added", "100644", b)
               for p, b in changed.items()}
    env = writer.EVENT_IDENTITY | {writer.WRITE_FLAG: "1", writer.REVIEW_FLAG: "1", "GITHUB_SHA": base,
          "GITHUB_WORKFLOW_SHA": base, "GITHUB_RUN_ID": run, "POINTIFY_LIBRARY_EVENT": raw}
    stage = {"state": "staged-review", "source": base, "head": head, "number": number,
             "run": run, "raw": raw, "release": release}
    branch = "automation/community-typed-event-" + base + "-" + writer.decode_typed_event(raw)["event"]["wake"]
    pr = {"number": number, "state": "open", "draft": False, "merged": False,
          "author_id": ACTOR_ID, "author": ACTOR, "head_repo": REPOSITORY_ID, "base_repo": REPOSITORY_ID,
          "head_ref": branch, "base_ref": "main", "head_sha": head, "base_sha": base,
          "mergeable": True, "mergeable_state": "clean", "changed_count": len(changed)}
    gate = {"repository_id": REPOSITORY_ID, "base_ref": "main", "base_sha": base, "active": True,
            "require_pr": True, "strict": True, "bypass_actors": (), "required_checks": {REVIEW_CHECK: 99}}
    args = dict(owner_scope=SCOPE, env=env, raw=raw, receipt=receipt, fresh_receipt=receipt,
                stage=stage, base_context=context, fresh_base_context=context, before_inventory=before,
                observed_inventory=observed, release_id=release, pr=pr, head_parents=(base,),
                current_base=base, changed_files=changed, diff_complete=True, native_gate=gate,
                check_runs={REVIEW_CHECK: (99, head, "success")})
    assert eligible_for_normal_merge(**args) == MergeIntent(number, head, base)
    def reject(**changes):
        try:
            eligible_for_normal_merge(**(args | changes))
        except Hold:
            return
        raise AssertionError("unsafe fixture accepted")
    reject(owner_scope=None)
    reject(env=env | {"GITHUB_ACTOR_ID": "1"})
    reject(stage=stage | {"state": "duplicate"})
    reject(stage=stage | {"number": number + 1})
    reject(current_base="c" * 40)
    reject(head_parents=(base, "c" * 40))
    reject(fresh_receipt=(b"stale", receipt[1], receipt[2]))
    reject(fresh_base_context=(context[0] + "stale", *context[1:]))
    reject(diff_complete=False)
    reject(changed_files=changed | {".github/workflows/x.yml": ("added", "100644", "bad")})
    bad = deepcopy(changed)
    p = plan.record["creatorPath"]
    bad[p] = (bad[p][0], bad[p][1], bad[p][2] + "wrong creator")
    reject(changed_files=bad)
    bad = deepcopy(changed)
    bad[writer.LEDGER] = ("modified", "100644", "wrong")
    reject(changed_files=bad)
    name = next(iter(observed))
    reject(observed_inventory=observed | {name: (observed[name][0], observed[name][1], "0" * 64)})
    reject(observed_inventory={k: v for k, v in observed.items() if k != name})
    reject(observed_inventory=observed | {"unrelated.png": (100, 2, "1" * 64)})
    reject(pr=pr | {"author_id": 1})
    reject(pr=pr | {"head_sha": "c" * 40})
    reject(pr=pr | {"draft": True})
    reject(native_gate=gate | {"strict": False})
    reject(native_gate=gate | {"bypass_actors": (ACTOR_ID,)})
    reject(native_gate=gate | {"required_checks": {}})
    reject(check_runs={REVIEW_CHECK: (99, base, "success")})
    reject(check_runs={REVIEW_CHECK: (100, head, "success")})
    reject(check_runs={REVIEW_CHECK: (99, head, "failure")})
    print("offline finalization eligibility contract: synthetic fixtures passed; no remote action")


if __name__ == "__main__":
    import sys
    if sys.argv[1:] != ["--self-test"]:
        raise SystemExit("inert source only")
    self_test()
