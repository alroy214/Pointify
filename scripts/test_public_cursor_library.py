import unittest

from firebase_gallery_catalog import Unavailable
from render_creator_github_files import LIBRARY_DIR, LIBRARY_RELEASE, render_public_cursor_library


def card(n, kind, day):
    return {"row": {"kind": kind, "stem": "cursor-" + f"{n:064x}",
                    "publishedAt": f"2025-01-{day:02d}T00:00:00Z",
                    "caption": {"vector": "Vector", "expert": "Expert"}[kind]},
            "pngDigest": "a" * 64, "profileDigest": "b" * 64}


def source(*cards, complete=True, revision="private-snapshot-revision"):
    return {"revision": revision, "complete": complete, "rows": list(cards)}


def assets(*cards):
    return {row["row"]["stem"] + "." + suffix: row[digest]
            for row in cards for suffix, digest in (("png", "pngDigest"), ("pointify", "profileDigest"))}


def render(*, regular, expert, previous=(), published=None):
    return render_public_cursor_library(
        regular=regular, expert=expert, previous_stems=frozenset(previous),
        public_assets=assets(*regular["rows"], *expert["rows"]) if published is None else published)


class LibraryTest(unittest.TestCase):
    def test_both_types_all_records_sorted_and_thumbnail_opens_page(self):
        old, recent = card(1, "vector", 1), card(2, "vector", 3)
        third, fourth = card(3, "expert", 2), card(4, "expert", 4)
        files, stale, retired = render(regular=source(old, recent), expert=source(third, fourth))
        index = files[f"{LIBRARY_DIR}/README.md"]
        self.assertEqual(5, len(files))
        self.assertLess(index.index(recent["row"]["stem"]), index.index(old["row"]["stem"]))
        self.assertLess(index.index(fourth["row"]["stem"]), index.index(third["row"]["stem"]))
        self.assertEqual(((), ()), (stale, retired))
        self.assertIn("## Regular", index)
        self.assertIn("## Expert", index)
        for row in (old, recent, third, fourth):
            stem = row["row"]["stem"]
            self.assertIn(f'<a href="cursors/{stem}.md"><img src="{LIBRARY_RELEASE}{stem}.png"', index)
            self.assertIn(f"{stem}.pointify", files[f"{LIBRARY_DIR}/cursors/{stem}.md"])
        self.assertNotIn("private-snapshot-revision", str(files))

    def test_incomplete_empty_and_mixed_revisions_refuse(self):
        for regular, expert in ((source(complete=False), source()), (source(), source(revision="later"))):
            with self.assertRaises(Unavailable):
                render(regular=regular, expert=expert)

    def test_wrong_or_missing_asset_digest_refuses_whole_output(self):
        old, new = card(1, "vector", 1), card(2, "expert", 2)
        for bad in ({}, assets(old, new) | {new["row"]["stem"] + ".png": "c" * 64}):
            with self.assertRaises(Unavailable):
                render(regular=source(old), expert=source(new), published=bad)

    def test_complete_rebuild_retires_only_prior_absent_entries(self):
        old, retained = card(1, "vector", 1), card(2, "expert", 2)
        old_stem = old["row"]["stem"]
        files, stale, retired = render(regular=source(), expert=source(retained),
                                       previous=[old_stem, retained["row"]["stem"]])
        self.assertNotIn(old_stem, str(files))
        self.assertEqual((f"{LIBRARY_DIR}/cursors/{old_stem}.md",), stale)
        self.assertEqual((old_stem,), retired)

    def test_cross_type_duplicate_refuses(self):
        with self.assertRaises(Unavailable):
            render(regular=source(card(1, "vector", 1)), expert=source(card(1, "expert", 1)))
