from json import loads
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from library_release_assets import LIBRARY_RELEASE, Unavailable
from propose_public_ledger_bootstrap import CANDIDATE_DIR, build_proposal, write_review_artifact
from test_read_public_cursor_library import Fixture
from test_refresh_managed_public_cursor_library import row


class ScopedLedgerCandidateTest(TestCase):
    def setUp(self):
        f = Fixture()
        self.bundle = (*f.sources, f.assets)
        self.reg = self.bundle[0]["rows"][0]["row"]["stem"]
        self.exp = self.bundle[1]["rows"][0]["row"]["stem"]
        self.sha = "a" * 40
        self.files = [row(i+1, n, b) for i, (n, b) in enumerate(f.assets.items())]
        self.browse = f"# Existing\n\n## Regular\n\nNo cursors listed\n\n## Expert\n\n[Curated](cursors/{self.exp}.md)\n"
        self.details = {stem: f"# {title}\n\nType: {kind}\n\nSample cursor\n\n"
                              f"{LIBRARY_RELEASE}{stem}.png\n{LIBRARY_RELEASE}{stem}.pointify\n"
                        for stem, title, kind in ((self.reg, "Vector", "Regular"),
                                                  (self.exp, "Expert", "Expert"))}
        self.context = (self.sha, 17, self.browse, self.details, self.files, False)

    def build(self, read=None, fresh=None):
        with patch("propose_public_ledger_bootstrap.LIBRARY_UNLISTED_STEMS", frozenset({self.reg})):
            return build_proposal(self.bundle, assert_fresh=fresh or (lambda: None),
                                  read_public_context=read or (lambda: self.context),
                                  reviewed_main=self.sha)

    def test_exact_preexisting_unlisted_pair_enters_ledger_not_browse(self):
        outputs, counts, _ = self.build()
        self.assertEqual(counts, (1, 1))
        self.assertEqual(outputs["README.md"], self.browse.encode())
        self.assertNotIn(self.reg.encode(), outputs["README.md"])
        ledger = loads(outputs["asset-index.json"])
        self.assertEqual({x["id"] for x in ledger["assets"]}, {x["id"] for x in self.files})
        self.assertEqual({x["name"] for x in ledger["assets"]}, set(self.bundle[2]))
        self.assertEqual(set(outputs), {"README.md", "asset-index.json"})

    def test_missing_pair_or_substituted_bytes_never_yields_partial_candidate(self):
        name = self.reg + ".png"
        for inventory in ([r for r in self.files if r["name"] != name],
                          [row(r["id"], name, b"replacement") if r["name"] == name else r for r in self.files]):
            with self.subTest(inventory=inventory):
                with self.assertRaises(Unavailable):
                    self.build(lambda: self.context[:4] + (inventory, False))

    def test_never_lists_a_suppressed_pair_or_guesses_its_name(self):
        revised = self.browse + f"[Guessed name](cursors/{self.reg}.md)\n"
        with self.assertRaises(Unavailable):
            self.build(lambda: self.context[:2] + (revised,) + self.context[3:])
        pages = self.details | {self.reg: self.details[self.reg].replace("# Vector", "# Unknown")}
        with self.assertRaises(Unavailable):
            self.build(lambda: self.context[:3] + (pages,) + self.context[4:])

    def test_new_ledger_or_github_stage_drift_invalidates_whole_candidate(self):
        for later in (self.context[:5] + (True,), ("b" * 40,) + self.context[1:]):
            versions = iter([self.context, later])
            with self.assertRaises(Unavailable):
                self.build(lambda: next(versions))

    def test_artifact_exactly_two_files_no_overwrite(self):
        outputs, _, _ = self.build()
        with TemporaryDirectory() as tmp:
            self.assertEqual(set(write_review_artifact(outputs, tmp)), set(outputs))
            self.assertEqual({p.name for p in (Path(tmp) / CANDIDATE_DIR).iterdir()}, set(outputs))
            with self.assertRaises(FileExistsError):
                write_review_artifact(outputs, tmp)
        with TemporaryDirectory() as tmp:
            with self.assertRaises(Unavailable):
                write_review_artifact(outputs | {"details.md": b"never"}, tmp)
            self.assertFalse(list(Path(tmp).iterdir()))
