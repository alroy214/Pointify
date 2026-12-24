"""Explicitly reviewed additive recovery, never a partial full-library manifest.

Normal separately approved callers supply exact target proofs and the fixed managed
release. Never retire, overwrite or infer creator attribution. The selected proof is
separate from established whole-library reconciliation.
"""
from copy import deepcopy
from dataclasses import dataclass
import re

from github_cursor_library_candidate import MAX_FILES
from library_release_assets import LIBRARY_RELEASE, STEM, Unavailable, _manifest
from refresh_managed_public_cursor_library import (
    LEDGER, MAX_GITHUB_OPS, ManagedPublicCandidate, _ledger_ids, _ledger_text, _row_identity,
)
from render_creator_github_files import (
    LIBRARY_DIR, LIBRARY_UNLISTED_STEMS, _library_card_tables, _library_source,
    render_public_cursor_library,
)

INDEX = f"{LIBRARY_DIR}/README.md"
SUFFIXES = ("png", "pointify")
BROWSED = re.compile(r"\]\(cursors/(cursor-[a-f0-9]{64})\.md\)")


@dataclass(frozen=True)
class RecoveryPlan:
    files: dict
    missing: tuple
    tracked: frozenset


def _names(stem):
    return {stem + "." + suffix for suffix in SUFFIXES}


def _add_regular_cards(index, rows):
    if not rows:
        return index
    start, end = "\n## Regular\n", "\n## Expert\n"
    if index.count(start) != 1 or index.count(end) != 1:
        raise Unavailable()
    before, regular = index.split(start)
    regular, after = regular.split(end)
    empty = "No cursors listed in this category yet."
    if empty in regular:
        if regular.strip() != empty:
            raise Unavailable()
        regular = "\n"
    elif not regular.endswith("\n"):
        raise Unavailable()
    elif not regular.endswith("\n\n"):
        regular += "\n"
    cards = "\n\n".join(_library_card_tables(rows))
    return before + start + regular + cards + "\n\n" + end[1:] + after


def plan_selected_recovery(bundle, *, selected, index, pages, prior_ledger, release_id, inventory):
    """Validate every canonical pair, then plan at most four explicitly reviewed Regular pairs.

    selected is a mapping of stable public stems to exact (pngDigest, profileDigest).
    Existing linked/canonical pairs may seed an absent ledger; unlinked existing
    pairs are never silently admitted. Initial recovery requires all selected pairs
    wholly absent from the fixed release and existing moderated pages.
    """
    if (type(bundle) is not tuple or len(bundle) != 3 or type(selected) is not dict
            or not 1 <= len(selected) <= MAX_GITHUB_OPS // 2 or type(index) is not str
            or not index.endswith("\n") or type(pages) is not dict
            or type(inventory) is not dict or type(release_id) is not int or release_id <= 0):
        raise Unavailable()
    _, expected, payloads = _manifest(lambda: bundle)
    for stem, digests in selected.items():
        if (type(stem) is not str or not STEM.fullmatch(stem) or stem in LIBRARY_UNLISTED_STEMS
                or type(digests) is not tuple or len(digests) != 2
                or tuple(expected.get(stem + "." + suffix) for suffix in SUFFIXES) != digests):
            raise Unavailable()
    if any(type(stem) is not str or not STEM.fullmatch(stem) or type(page) is not str
           or not page.endswith("\n") for stem, page in pages.items()):
        raise Unavailable()
    prior = frozenset(pages)
    browsed = frozenset(BROWSED.findall(index))
    if not browsed <= prior:
        raise Unavailable()
    ledger = _ledger_ids(prior_ledger, release_id, prior)
    if any(inventory.get(name) != identity for name, identity in ledger.items()):
        raise Unavailable()
    if any(identity[1:] != (len(payloads[name]), expected[name]) for name, identity in inventory.items()
           if name in expected):
        raise Unavailable()
    if len({identity[0] for identity in inventory.values()}) != len(inventory):
        raise Unavailable()
    linked = {name for stem in browsed for name in _names(stem)}
    for stem in browsed:
        if (not _names(stem) <= inventory.keys() & expected.keys()
                or any(LIBRARY_RELEASE + name not in pages[stem] for name in _names(stem))):
            raise Unavailable()
    # Initial create-only operation: no selected existing page or even one asset
    # may be adopted. Any interrupted batch needs a separate reviewed resume.
    selected_names = {name for stem in selected for name in _names(stem)}
    if set(selected) & prior or selected_names & inventory.keys():
        raise Unavailable()
    regular, expert, _ = bundle
    dates, undated = _library_source(regular, kind="vector", public_assets=expected, stems=set())
    rows = [row for row in dates + undated if row["stem"] in selected]
    if {row["stem"] for row in rows} != set(selected):
        raise Unavailable()
    # Full pure rendering validates both complete snapshot sections; use only selected new pages.
    generated, _, _ = render_public_cursor_library(
        regular=regular, expert=expert, public_assets=expected, previous_stems=prior,
    )
    fresh_rows = [row for row in rows if row["stem"] not in browsed]
    files = {f"{LIBRARY_DIR}/cursors/{stem}.md": page for stem, page in pages.items()}
    for row in fresh_rows:
        path = f"{LIBRARY_DIR}/cursors/{row['stem']}.md"
        if path in files:
            raise Unavailable()
        files[path] = generated[path]
    files[INDEX] = _add_regular_cards(index, fresh_rows)
    if len(files) + 1 > MAX_FILES:
        raise Unavailable()
    missing = tuple(sorted(selected_names))
    if len(missing) > MAX_GITHUB_OPS:
        raise Unavailable()
    # Explicit old ledger rows survive, even if unlinked; no new unlinked adoption.
    tracked = frozenset(ledger) | linked | selected_names
    return RecoveryPlan(files, missing, frozenset(tracked))


class SelectivePublicCandidate(ManagedPublicCandidate):
    """Separate normal candidate ref, never the normal full refresh's staging ref."""
    def __init__(self, client, main):
        super().__init__(client, main)
        self.branch = "automation/community-cursor-library-selective-" + self.main
        self.ref = "refs/heads/" + self.branch

    def read_selective_context(self):
        pages, _creators, ledger = self.read_context()
        entries, _, _ = self._baseline()
        return self._text(entries["README.md"]), pages, ledger


def recover_selected_public_library(bundle, *, selected, read_current_bundle, candidate, release):
    """Create only reviewed missing assets; stage only after exact final fresh proof.

    A partial failure leaves confirmed uploads intact, requiring separately reviewed
    recovery. No implicit resume or adoption, and no page or ledger is staged until
    every selected pair has independent identity.
    """
    if not callable(read_current_bundle):
        raise Unavailable()
    baseline = deepcopy(bundle)
    proof = _manifest(lambda: baseline)
    _, expected, payloads = proof

    def assert_fresh():
        fresh = read_current_bundle()
        if _manifest(lambda: fresh) != proof or fresh != baseline:
            raise Unavailable()

    release_id = release.release_id()

    def observe():
        candidate.assert_current_main()
        if release.release_id() != release_id:
            raise Unavailable()
        rows = release.list_assets(release_id)
        result = dict(_row_identity(row) for row in rows.values())
        if (result.keys() != rows.keys() or len({x[0] for x in result.values()}) != len(result)
                or len(result) > MAX_FILES * 2):
            raise Unavailable()
        return result

    index, pages, ledger = candidate.read_selective_context()
    inventory = observe()
    plan = plan_selected_recovery(baseline, selected=selected, index=index, pages=pages,
                                  prior_ledger=ledger, release_id=release_id, inventory=inventory)
    candidate.preflight(set(plan.files) | {LEDGER}, ())
    if plan.missing:
        assert_fresh()  # same full-writer freshness bracket before bounded create-only batch
        if observe() != inventory:
            raise Unavailable()
    for name in plan.missing:
        if observe() != inventory:
            raise Unavailable()
        actual, identity = _row_identity(release.upload_asset(release_id, name, payloads[name]))
        if (actual != name or identity[1:] != (len(payloads[name]), expected[name])
                or identity[0] in {row[0] for row in inventory.values()}):
            raise Unavailable()
        inventory[name] = identity
    if observe() != inventory or not plan.tracked <= inventory.keys():
        raise Unavailable()
    final_files = dict(plan.files)
    final_files[LEDGER] = _ledger_text(release_id, {name: inventory[name] for name in plan.tracked})

    def immediately_before_pages():
        assert_fresh()
        if observe() != inventory or candidate.read_selective_context() != (index, pages, ledger):
            raise Unavailable()

    return candidate.stage(final_files, (), (), before_update=immediately_before_pages), len(plan.missing)


def plan_exact_selected_recovery(proof, *, alias, selected, index, pages, prior_ledger, release_id, inventory):
    """Add only freshly proved target rows; never assert unrelated rows are current.

    An absent ledger becomes a deliberately partial ledger of selected new pairs.
    Existing untracked pages/assets/creator links must await a separate complete
    reconciliation; their current GitHub links are not source visibility evidence.
    """
    from hashlib import sha256
    from render_creator_github_files import _rows, _library_image, _library_title, LIBRARY_CREATOR_PLACEHOLDER
    from selected_regular_library_client import SelectedRegularProof, request_for

    targets = request_for(alias, selected)["targets"]
    if (type(proof) is not SelectedRegularProof or proof.alias != alias
            or type(proof.rows) is not tuple or type(proof.assets) is not dict
            or len(proof.rows) != len(targets) or type(index) is not str or not index.endswith("\n")
            or type(pages) is not dict or type(inventory) is not dict
            or type(release_id) is not int or release_id <= 0):
        raise Unavailable()
    if any(type(stem) is not str or not STEM.fullmatch(stem) or type(page) is not str
           or not page.endswith("\n") for stem, page in pages.items()):
        raise Unavailable()
    prior = frozenset(pages)
    browsed = frozenset(BROWSED.findall(index))
    if not browsed <= prior:
        raise Unavailable()
    for stem in browsed:
        # Only verify unchanged public GitHub link structure, not current Firebase visibility.
        if (not _names(stem) <= inventory.keys()
                or any(LIBRARY_RELEASE + name not in pages[stem] for name in _names(stem))):
            raise Unavailable()
    ledger = _ledger_ids(prior_ledger, release_id, prior)
    if any(inventory.get(name) != identity for name, identity in ledger.items()):
        raise Unavailable()
    if len({identity[0] for identity in inventory.values()}) != len(inventory):
        raise Unavailable()
    selected_names = {name for stem in selected for name in _names(stem)}
    if (set(selected) & (prior | LIBRARY_UNLISTED_STEMS) or selected_names & inventory.keys()
            or proof.assets.keys() != selected_names or len(selected_names) > MAX_GITHUB_OPS):
        raise Unavailable()
    rows = _rows(list(proof.rows), frozenset(selected))
    if tuple(row["stem"] for row in rows) != tuple(target["stem"] for target in targets):
        raise Unavailable()
    for target, row in zip(targets, rows, strict=True):
        if row["kind"] != "vector" or row["caption"] != "Vector":
            raise Unavailable()
        for suffix, key in (("png", "pngSha256"), ("pointify", "profileSha256")):
            body = proof.assets[row["stem"] + "." + suffix]
            if type(body) is not bytes or sha256(body).hexdigest() != target[key]:
                raise Unavailable()
    files = {f"{LIBRARY_DIR}/cursors/{stem}.md": page for stem, page in pages.items()}
    for row in rows:
        stem, title = row["stem"], _library_title(row)
        path = f"{LIBRARY_DIR}/cursors/{stem}.md"
        if path in files:
            raise Unavailable()
        files[path] = "\n\n".join((
            f"# {title}", "Type: Regular", LIBRARY_CREATOR_PLACEHOLDER,
            f'<a href="{LIBRARY_RELEASE}{stem}.png">{_library_image(stem, title, 260)}</a>',
            (f"[**Download image**]({LIBRARY_RELEASE}{stem}.png) · "
             f"[**Download cursor profile**]({LIBRARY_RELEASE}{stem}.pointify)"),
            "[Back to the cursor library](../README.md)",
        )) + "\n"
    files[INDEX] = _add_regular_cards(index, rows)
    if len(files) + 1 > MAX_FILES:
        raise Unavailable()
    return RecoveryPlan(files, tuple(sorted(selected_names)), frozenset(ledger) | selected_names)


def recover_exact_selected_public_library(proof, *, alias, selected, read_current_proof, candidate, release):
    """Existing create-only bracket, but only fresh selected authority is needed.

    No fallback to whole proof or stored receipts, no adoption, deletion or replacement.
    The existing full reconciliation remains an independent operation.
    """
    from hashlib import sha256
    if not callable(read_current_proof):
        raise Unavailable()
    baseline = deepcopy(proof)
    release_id = release.release_id()

    def assert_fresh():
        if read_current_proof() != baseline:
            raise Unavailable()

    def observe():
        candidate.assert_current_main()
        if release.release_id() != release_id:
            raise Unavailable()
        rows = release.list_assets(release_id)
        result = dict(_row_identity(row) for row in rows.values())
        if (result.keys() != rows.keys() or len({x[0] for x in result.values()}) != len(result)
                or len(result) > MAX_FILES * 2):
            raise Unavailable()
        return result

    index, pages, ledger = candidate.read_selective_context()
    inventory = observe()
    plan = plan_exact_selected_recovery(baseline, alias=alias, selected=selected, index=index, pages=pages,
                                        prior_ledger=ledger, release_id=release_id, inventory=inventory)
    candidate.preflight(set(plan.files) | {LEDGER}, ())
    assert_fresh()
    if observe() != inventory:
        raise Unavailable()
    for name in plan.missing:
        if observe() != inventory:
            raise Unavailable()
        payload = baseline.assets[name]
        actual, identity = _row_identity(release.upload_asset(release_id, name, payload))
        if (actual != name or identity[1:] != (len(payload), sha256(payload).hexdigest())
                or identity[0] in {row[0] for row in inventory.values()}):
            raise Unavailable()
        inventory[name] = identity
    if observe() != inventory or not plan.tracked <= inventory.keys():
        raise Unavailable()
    final_files = dict(plan.files)
    final_files[LEDGER] = _ledger_text(release_id, {name: inventory[name] for name in plan.tracked})

    def immediately_before_pages():
        assert_fresh()
        if observe() != inventory or candidate.read_selective_context() != (index, pages, ledger):
            raise Unavailable()

    return candidate.stage(final_files, (), (), before_update=immediately_before_pages), len(plan.missing)
