from json import loads
from unittest import TestCase
from unittest.mock import patch

from library_release_assets import LIBRARY_RELEASE, Unavailable
from review_public_ledger_bootstrap import inspect_bootstrap
from test_read_public_cursor_library import Fixture
from test_refresh_managed_public_cursor_library import row
import verify_public_cursor_library_workflow as verifier


class PublicLedgerBootstrapTest(TestCase):
    def setUp(self):
        fixture = Fixture()
        self.bundle = (*fixture.sources, fixture.assets)
        self.current = next(iter(fixture.assets)).rsplit(".", 1)[0]
        self.orphan = "cursor-" + "f" * 64
        self.files = [row(i + 1, n, b) for i, (n, b) in enumerate(fixture.assets.items())]
        self.files += [row(50 + i, f"{self.orphan}.{ext}", b"old") for i, ext in enumerate(("png", "pointify"))]
        self.public = ("a" * 40, 17,
                       f"[known](cursors/{self.current}.md)\n[older](cursors/{self.orphan}.md)\n",
                       {stem: f"{LIBRARY_RELEASE}{stem}.png\n{LIBRARY_RELEASE}{stem}.pointify\n"
                        for stem in (self.current, self.orphan)}, self.files, False)

    def inspect(self, read=None, fresh=None):
        return inspect_bootstrap(self.bundle, assert_fresh=fresh or (lambda: None),
                                 read_public_context=read or (lambda: self.public))

    def test_only_exact_current_public_pairs_enter_proposal(self):
        result = self.inspect()
        self.assertEqual(result["eligible_pairs"], 1)
        self.assertGreaterEqual(result["existing_unadopted_pairs"], 1)
        entries = loads(result["proposed_ledger"])["assets"]
        self.assertEqual({r["name"] for r in entries}, {self.current + ".png", self.current + ".pointify"})
        self.assertEqual({r["id"] for r in entries},
                         {r["id"] for r in self.files if r["name"].startswith(self.current)})

    def test_unlinked_exact_mismatch_and_noncanonical_remain_separate(self):
        unlinked = self.public[:2] + ("# Empty browse\n",) + self.public[3:]
        result = self.inspect(lambda: unlinked)
        self.assertIsNone(result["proposed_ledger"])
        self.assertGreater(result["unlinked_exact_current_pairs"], 0)
        self.assertEqual(result["unlinked_no_current_pair"], 1)
        exact = result["unlinked_exact_current_pairs"]
        name = self.current + ".png"
        self.files[:] = [row(r["id"], name, b"substituted") if r["name"] == name else r for r in self.files]
        result = self.inspect(lambda: unlinked)
        self.assertEqual(result["unlinked_exact_current_pairs"], exact - 1)
        self.assertEqual(result["unlinked_current_mismatched_pairs"], 1)
        self.assertIsNone(result["proposed_ledger"])

    def test_mismatched_digest_never_adopts_one_member_of_pair(self):
        name = self.current + ".png"
        self.files[:] = [row(r["id"], name, b"substituted") if r["name"] == name else r for r in self.files]
        result = self.inspect()
        self.assertIsNone(result["proposed_ledger"])
        self.assertEqual(result["eligible_pairs"], 0)

    def test_drift_in_main_release_or_identity_stops_whole_review(self):
        for current in (("b" * 40,) + self.public[1:], (self.public[0], 18) + self.public[2:]):
            calls = iter([self.public, current])
            with self.assertRaises(Unavailable):
                self.inspect(lambda: next(calls))

    def test_existing_or_unread_ledger_never_bootstraps(self):
        for seen in (True, None):
            with self.assertRaises(Unavailable):
                self.inspect(lambda: self.public[:5] + (seen,))

    def test_stale_canonical_source_stops_even_exact_public_pairs(self):
        def stale():
            raise Unavailable()
        with self.assertRaises(Unavailable):
            self.inspect(fresh=stale)


class ProtectedLedgerReviewOptInTest(TestCase):
    def setUp(self):
        self.reviewed = "a" * 40
        self.env = verifier._EXPECTED | {
            "POINTIFY_LIBRARY_BOOTSTRAP_REVIEWED_SHA": self.reviewed,
            "GITHUB_SHA": self.reviewed, "GITHUB_WORKFLOW_SHA": self.reviewed,
            "GITHUB_ACTOR": "alroy214", "GITHUB_ACTOR_ID": "31711733",
            "GITHUB_TRIGGERING_ACTOR": "alroy214", "GITHUB_RUN_ATTEMPT": "1",
        }

    def test_unreviewed_or_other_owner_never_mints_oidc(self):
        for changed in ({"GITHUB_RUN_ATTEMPT": "2"}, {"GITHUB_ACTOR_ID": "999"},
                        {"GITHUB_REF": "refs/heads/other"}, {"GITHUB_WORKFLOW_SHA": "b" * 40},
                        {"POINTIFY_LIBRARY_BOOTSTRAP_REVIEWED_SHA": ""}):
            with patch.object(verifier, "_open_verified_session") as session:
                with self.assertRaises(Unavailable):
                    verifier.review_bootstrap_from_workflow(self.env | changed)
                session.assert_not_called()

    def test_exact_owner_review_returns_only_counts(self):
        marker = ({"rows": [{"row": {"caption": title}}
                            for title in ("Mint Frame", "Mint Frame", "mint frame", "Vector")]}, None, None)
        future = {"eligible_pairs": 6, "current_unmatched_pairs": 3, "existing_unadopted_pairs": 3,
                  "browse_without_exact_pair": 0, "unlinked_exact_current_pairs": 3,
                  "unlinked_current_mismatched_pairs": 0, "unlinked_no_current_pair": 0,
                  "proposed_ledger": "never returned"}
        with patch.object(verifier, "_open_verified_session", return_value=(marker, None)) as session, \
                patch("review_public_ledger_bootstrap.inspect_bootstrap", return_value=future) as inspect:
            self.assertEqual((6, 3, 3, 0, 3, 0, 0, 1, 1), verifier.review_bootstrap_from_workflow(self.env))
            session.assert_called_once_with(self.env, capture=True, defer_initial_refresh=True)
            self.assertIs(inspect.call_args.args[0], marker)
