"""Pure, fail-closed review of one gallery promotion; this module cannot write."""
import re

from library_release_assets import STEM, Unavailable, _manifest
from refresh_managed_public_cursor_library import LEDGER, _ledger_ids, _ledger_text
from review_public_ledger_bootstrap import _observed

DOCS = "docs/community-cursor-library"
INDEX = f"{DOCS}/README.md"
CREATOR = re.compile(rf"{DOCS}/creators/[a-z][a-z0-9_]{{2,63}}/README[.]md")
DETAIL = re.compile(rf"{DOCS}/cursors/cursor-[a-f0-9]{{64}}[.]md")
HEX = re.compile(r"[a-f0-9]{64}")
COMMIT = re.compile(r"[a-f0-9]{40}")
FIELDS = {"repo_id", "workflow", "actor", "actor_id", "ref", "attempt",
          "wake", "operation", "stem", "revision", "base", "candidate"}


def require(condition):
    if not condition:
        raise Unavailable()


def _same_changes(value, planned):
    require(type(value) is dict and type(planned) is dict and value == planned and 3 <= len(value) <= 80)
    for path, data in value.items():
        require(type(path) is str and (
            path in (INDEX, LEDGER) or CREATOR.fullmatch(path) or DETAIL.fullmatch(path)))
        require(data is None or (type(data) is bytes and 0 < len(data) <= 100_000))
    require(type(value.get(INDEX)) is bytes and type(value.get(LEDGER)) is bytes)


def verify_guarded_handoff(*, read_authentic_event, read_canonical_bundle, assert_fresh,
                           read_current_main, read_prior_context, read_release,
                           read_complete_transition, render_verified_changes):
    """Verify and return counts, not even a ref-update command.

    All callbacks are reserved for trusted in-process readers. The event reader
    must authenticate a server committed-operation receipt and its matching
    trusted GitHub App wake; a workflow input, release snapshot or test fixture
    can never serve as a production receipt. Git reader must compare exact
    immutable trees end-to-end (complete, not PR pagination). Render callback
    must compute the exact content with the protected renderer, never copy it
    from the candidate. Prior reader attests the exact base tree and fixed
    managed release identity. No production wiring exists in this change.
    """
    try:
        e = read_authentic_event()
        require(type(e) is dict and set(e) == FIELDS)
        require(e["repo_id"] == 1485379041 and e["workflow"] == "community-cursor-library-event.yml" and
                e["actor"] == "pointify-gallery-events[bot]" and e["actor_id"] == 371642217 and
                e["ref"] == "refs/heads/main" and e["attempt"] == 1)
        require(type(e["wake"]) is str and HEX.fullmatch(e["wake"]) and
                type(e["stem"]) is str and STEM.fullmatch(e["stem"]) and
                all(type(e[k]) is str and COMMIT.fullmatch(e[k]) for k in ("base", "candidate")) and
                e["base"] != e["candidate"] and e["operation"] in {"publish", "hide", "delete"})
        base, head, stem = e["base"], e["candidate"], e["stem"]
        require(read_current_main() == base)
        bundle = read_canonical_bundle()
        revision, expected, payloads = _manifest(lambda: bundle)
        require(revision == e["revision"])
        baser, rid, prior_ledger, moderated = read_prior_context(base)
        require(baser == base and type(rid) is int and rid > 0 and type(prior_ledger) is str and
                type(moderated) is frozenset)
        old = _ledger_ids(prior_ledger, rid, moderated)
        release_id, release_rows = read_release()
        require(release_id == rid)
        present = _observed(release_rows)
        require(expected.keys() <= present.keys())
        new = {n: present[n] for n in expected}
        require(all(new[n][1:] == (len(payloads[n]), expected[n]) for n in expected))
        for name in old.keys() & new.keys():
            require(old[name] == new[name])
        pair = {stem + ".png", stem + ".pointify"}
        if e["operation"] == "publish":
            require(set(new) - set(old) == pair and not (set(old) - set(new)))
        else:
            require(set(old) - set(new) == pair and not (set(new) - set(old)) and not (pair & present.keys()))
        target = f"{DOCS}/cursors/{stem}.md"
        transition = read_complete_transition(base, head)
        require(type(transition) is dict and set(transition) == {"complete", "base", "head", "parents", "changes"} and
                transition["complete"] is True and transition["base"] == base and transition["head"] == head and
                transition["parents"] == [base])
        changes = transition["changes"]
        plan = render_verified_changes(bundle, e["operation"], stem)
        _same_changes(changes, plan)
        require(changes[LEDGER] == _ledger_text(rid, new).encode() and target in changes)
        if e["operation"] == "publish":
            require(type(changes[target]) is bytes)
        else:
            require(changes[target] is None)
        assert_fresh()
        rrid, rows = read_release()
        require(rrid == rid and _observed(rows) == present and read_current_main() == base and
                read_authentic_event() == e)
        assert_fresh()
        require(read_current_main() == base)
        return {"checked_docs": len(changes), "checked_managed_pairs": len(new) // 2}
    except (KeyError, TypeError, ValueError, OSError):
        raise Unavailable() from None
