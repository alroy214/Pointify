from unittest import TestCase

from library_release_assets import Unavailable
from refresh_managed_public_cursor_library import LEDGER, _ledger_text
from review_public_gallery_promotion_handoff import DOCS, INDEX, verify_guarded_handoff
from review_public_ledger_bootstrap import _observed
from test_read_public_cursor_library import Fixture
from test_refresh_managed_public_cursor_library import row


class GuardedPromotionTest(TestCase):
    def setUp(self):
        f = Fixture()
        self.bundle = (*f.sources, f.assets)
        self.stem = next(iter(f.assets)).rsplit(".", 1)[0]
        self.before, self.after = "a" * 40, "b" * 40
        self.rows = [row(i+1, n, b) for i, (n, b) in enumerate(f.assets.items())]
        self.inventory = _observed(self.rows)
        self.old = {n: v for n, v in self.inventory.items() if not n.startswith(self.stem + ".")}
        self.event = {"repo_id": 1485379041, "workflow": "community-cursor-library-event.yml",
                      "actor": "pointify-gallery-events[bot]", "actor_id": 371642217,
                      "ref": "refs/heads/main", "attempt": 1, "wake": "f" * 64, "operation": "publish",
                      "stem": self.stem, "revision": self.bundle[0]["revision"], "base": self.before,
                      "candidate": self.after}
        self.target = f"{DOCS}/cursors/{self.stem}.md"
        self.changes = {INDEX: b"# exact current public index\n",
                        LEDGER: _ledger_text(17, self.inventory).encode(), self.target: b"# public candidate\n"}
        self.comparison = {"complete": True, "base": self.before, "head": self.after,
                           "parents": [self.before], "changes": dict(self.changes)}
        self.reads = dict(read_authentic_event=lambda: dict(self.event), read_canonical_bundle=lambda: self.bundle,
                          assert_fresh=lambda: None, read_current_main=lambda: self.before,
                          read_prior_context=lambda _: (self.before, 17, _ledger_text(17, self.old),
                              frozenset(n.rsplit(".", 1)[0] for n in self.old)),
                          read_release=lambda: (17, self.rows), read_complete_transition=lambda *_: self.comparison,
                          render_verified_changes=lambda *_: self.changes)

    def test_exact_handoff_returns_counts_only(self):
        self.assertEqual({"checked_docs": 3, "checked_managed_pairs": len(self.rows)//2},
                         verify_guarded_handoff(**self.reads))

    def test_mismatched_event_or_ancestry_never_promotes(self):
        for changes in ({"actor_id": 123}, {"wake": "opaque rather than a hash"}, {"revision": "old"}):
            with self.subTest(changes=changes):
                with self.assertRaises(Unavailable):
                    verify_guarded_handoff(**(self.reads | {"read_authentic_event": lambda: self.event | changes}))
        self.comparison["parents"] = ["b" * 40]
        with self.assertRaises(Unavailable):
            verify_guarded_handoff(**self.reads)

    def test_unrelated_path_rejected_even_if_observer_and_plan_agree(self):
        self.changes[".github/workflows/unrelated.yml"] = b"unrelated"
        self.comparison["changes"] = dict(self.changes)
        with self.assertRaises(Unavailable):
            verify_guarded_handoff(**self.reads)

    def test_changed_content_missing_baseline_or_drift_fails_closed(self):
        with self.assertRaises(Unavailable):
            verify_guarded_handoff(**(self.reads | {"read_prior_context": lambda _: (self.before, 17, None, frozenset())}))
        def stale():
            raise Unavailable()
        with self.assertRaises(Unavailable):
            verify_guarded_handoff(**(self.reads | {"assert_fresh": stale}))
        self.comparison["changes"][INDEX] = b"not the protected renderer result"
        with self.assertRaises(Unavailable):
            verify_guarded_handoff(**self.reads)

    def test_hide_and_delete_require_both_previous_public_assets_retired(self):
        keep = lambda n: not n.startswith(self.stem + ".")
        regular, expert, assets = self.bundle
        filtered = lambda snapshot: snapshot | {
            "rows": [r for r in snapshot["rows"] if r["row"]["stem"] != self.stem]}
        bundle = (filtered(regular), filtered(expert), {n: data for n, data in assets.items() if keep(n)})
        current = [r for r in self.rows if keep(r["name"])]
        plan = {INDEX: b"# exact retired public index\n", LEDGER: _ledger_text(17, self.old).encode(),
                self.target: None}
        prior = (self.before, 17, _ledger_text(17, self.inventory),
                 frozenset(n.rsplit(".", 1)[0] for n in self.inventory))
        for op in ("hide", "delete"):
            with self.subTest(op=op):
                reads = self.reads | {
                    "read_authentic_event": lambda: self.event | {"operation": op},
                    "read_canonical_bundle": lambda: bundle,
                    "read_prior_context": lambda _: prior,
                    "read_release": lambda: (17, current),
                    "read_complete_transition": lambda *_: self.comparison | {"changes": plan},
                    "render_verified_changes": lambda *_: plan,
                }
                self.assertEqual(3, verify_guarded_handoff(**reads)["checked_docs"])
                with self.assertRaises(Unavailable):
                    verify_guarded_handoff(**(reads | {"read_release": lambda: (17, self.rows)}))
