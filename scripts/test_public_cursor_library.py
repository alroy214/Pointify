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

    def test_undated_regular_is_second_table_inside_regular_section(self):
        a, b = card(17, "vector", 3), card(15, "vector", 1)
        dated, expert = card(2, "vector", 2), card(1, "expert", 4)
        for item in (a, b):
            item["row"]["publishedAt"] = None
        files, _, _ = render(regular=source(a, dated, b), expert=source(expert))
        rev, _, _ = render(regular=source(b, dated, a), expert=source(expert))
        self.assertEqual(files, rev)
        index = files[f"{LIBRARY_DIR}/README.md"]
        marker = index.index("## Expert")
        self.assertEqual(2, index[index.index("## Regular"):marker].count("| :---: | :---: | :---: |"))
        self.assertLess(index.index(dated["row"]["stem"]), marker)
        self.assertLess(marker, index.index(expert["row"]["stem"]))
        self.assertLess(index.index(b["row"]["stem"]), marker)
        self.assertLess(index.index(dated["row"]["stem"]), index.index(b["row"]["stem"]))
        self.assertLess(index.index(b["row"]["stem"]), index.index(a["row"]["stem"]))
        self.assertNotIn("Publication date unknown", str(files))
        self.assertNotIn("2025-01-03", str(files))

    def test_explicit_unknown_expert_keeps_all_rows_and_opaque_order(self):
        dated, a, b = card(3, "expert", 4), card(8, "expert", 3), card(6, "expert", 1)
        regular = card(2, "vector", 2)
        for row in (regular, a, b):
            row["row"]["publishedAt"] = None
        files, stale, retired = render(regular=source(regular), expert=source(a, dated, b))
        flipped, _, _ = render(regular=source(regular), expert=source(b, a, dated))
        self.assertEqual(files, flipped)
        self.assertEqual((5, (), ()), (len(files), stale, retired))
        index = files[f"{LIBRARY_DIR}/README.md"]
        expert = index[index.index("## Expert"):]
        self.assertEqual(2, expert.count("| :---: | :---: | :---: |"))
        self.assertLess(index.index(dated["row"]["stem"]), index.index(b["row"]["stem"]))
        self.assertLess(index.index(b["row"]["stem"]), index.index(a["row"]["stem"]))
        for row in (a, b):
            stem = row["row"]["stem"]
            page = files[f"{LIBRARY_DIR}/cursors/{stem}.md"]
            self.assertIn("Type: Expert", page)
            self.assertNotIn("Publication date unknown", page)
            self.assertIn(stem + ".png", page)
            self.assertIn(stem + ".pointify", page)

    def test_examples_and_replaced_cards_are_unlisted_only(self):
        from render_creator_github_files import LIBRARY_UNLISTED_STEMS
        selected = card(1, "vector", 1)
        stem = sorted(LIBRARY_UNLISTED_STEMS)[0]
        selected["row"]["stem"] = stem
        other = card(2, "expert", 1)
        files, stale, retired = render(regular=source(selected), expert=source(other),
                                       previous=[stem, other["row"]["stem"]])
        index = files[f"{LIBRARY_DIR}/README.md"]
        self.assertNotIn(stem, index)
        self.assertIn(other["row"]["stem"], index)
        self.assertIn(f"{LIBRARY_DIR}/cursors/{stem}.md", files)
        self.assertEqual(((), ()), (stale, retired))
        self.assertIn("No cursors listed in this category yet.", index)
        self.assertNotIn("Added ", index)
        self.assertIn('width="47" height="47"', index)
        self.assertIn("Creator: Sample cursor", index)

    def test_unknown_is_explicit_and_still_requires_exact_assets_for_both_kinds(self):
        for kind in ("vector", "expert"):
            row = card(1, kind, 1)
            for value in (False, "unknown", "2025-02-30T00:00:00Z"):
                row["row"]["publishedAt"] = value
                with self.assertRaises(Unavailable):
                    render(regular=source(*([row] if kind == "vector" else [])),
                           expert=source(*([row] if kind == "expert" else [])))
            row["row"]["publishedAt"] = None
            sides = {"regular": source(row) if kind == "vector" else source(),
                     "expert": source(row) if kind == "expert" else source()}
            for suffix in (".png", ".pointify"):
                wrong = assets(row) | {row["row"]["stem"] + suffix: "c" * 64}
                with self.assertRaises(Unavailable):
                    render(**sides, published=wrong)
            del row["row"]["publishedAt"]
            with self.assertRaises(Unavailable):
                render(**sides)

    def test_newest_three_and_per_creator_still_require_publication_dates(self):
        from render_creator_github_files import render_community_table, render_creator_candidate
        for kind in ("vector", "expert"):
            row = card(1, kind, 1)["row"]
            row["publishedAt"] = None
            exact = frozenset({row["stem"]})
            with self.assertRaises(Unavailable):
                render_community_table([row], confirmed_assets=exact, verified_live_creator_for_stem={})
            with self.assertRaises(Unavailable):
                render_creator_candidate(
                    [row], alias="a" * 32, public_name="Fixture", confirmed_assets=exact,
                    verified_live_creator_for_stem={}, completeness_attested=True,
                    deployed_cutover="2025-01-01T00:00:00Z", trusted_enrolled_at="2025-01-02T00:00:00Z",
                )


class VerifiedCreatorLibraryTest(unittest.TestCase):
    def setUp(self):
        self._regular = card(210, "vector", 2)
        self._expert = card(211, "expert", 1)
        self._other = card(212, "expert", 1)
        self._creator = {"alias": "a" * 32, "publicHandle": "fixture_creator_9024",
                         "complete": True, "stems": frozenset(
                             row["row"]["stem"] for row in (self._regular, self._expert))}

    def make(self, *creators, revision="private-snapshot-revision"):
        from render_creator_github_files import render_verified_library_creator_views
        return render_verified_library_creator_views(
            regular=source(self._regular), expert=source(self._expert, self._other),
            public_assets=assets(self._regular, self._expert, self._other),
            creators=creators, revision=revision,
        )

    def test_verified_name_links_to_matching_regular_and_expert_gallery_only(self):
        out = self.make(self._creator)
        index = out[f"{LIBRARY_DIR}/README.md"]
        alias = self._creator["alias"]
        profile = out[f"{LIBRARY_DIR}/creators/{alias}/README.md"]
        self.assertEqual(2, index.count(f"Creator: [`fixture_creator_9024`](creators/{alias}/)"))
        self.assertIn("Creator: Sample cursor", index)
        self.assertIn("## Regular", profile)
        self.assertIn("## Expert", profile)
        self.assertEqual(2, profile.count('width="47" height="47"'))
        for stem in self._creator["stems"]:
            self.assertIn(f"../../cursors/{stem}.md", profile)
        self.assertNotIn(self._other["row"]["stem"], profile)
        self.assertNotIn("private-snapshot-revision", str(out))

    def test_partial_unknown_or_ambiguous_attribution_refuses_to_stage(self):
        c = self._creator
        for candidate in (c | {"complete": False}, c | {"publicHandle": "bad/handle"},
                          c | {"stems": frozenset({"cursor-" + "e" * 64})}):
            with self.assertRaises(Unavailable):
                self.make(candidate)
        with self.assertRaises(Unavailable):
            self.make(c, c | {"alias": "b" * 32, "publicHandle": "other_1"})
        with self.assertRaises(Unavailable):
            self.make(c, revision="wrong")
        self.assertEqual({f"{LIBRARY_DIR}/README.md"}, self.make().keys())
