"""Exact reviewed original Regular metadata; not general owner attribution.

The three historical native vector titles and public creator were independently
verified from the same owner-scoped source and exact release bytes before this
review. Bind only those exact stems and BOTH SHA-256 values. The protected proof
must precede rendering; a file name or untrusted client data alone is insufficient.
New markers require a system-generated approved public label from canonical allowed
fields and actual enrolled creator, bound to current revision; never use private local
name/free text or extend this historical map with guessed names.
No network, asset mutation, private owner ID, or publishing operation here.
"""

REVIEWED_ORIGINALS = {
    "cursor-0fc1a70906149b0088a94106d156bcd14090d5bc1436ad052c21d626d645ce7f": (
        "e9919f7e54d8a74142b3a788bd9aaf5f73e8aabb3c71238236910825d6b54642",
        "2f5b9ef33db01cece4d5b5e1e6c18d9c028e3314cd97b935c6fef9fdcb890e5d",
        "Mint Frame"),
    "cursor-8169bac2b142a819c2a39475cfd02af8e8cddc4e58d02968d34cd567eb514fbc": (
        "737a0945ad37a4051321c5399646e2613bc0333eb7cc9cd5f18830d830b8c9e4",
        "27fb94eba5f298b9d7fe33505518db377a5f9351125ad8b92bc5193f4bf4b3dc",
        "Ivory Tide"),
    "cursor-a0eb740d3332d79915a466094d4a61af08247aa05c21e16b248c882ae39879ae": (
        "c2a8887480f6b6804753fb4a13ef963aea7e3ea617d7b28d4d0148a2d62f9064",
        "872c0db3ef5729ea15b69842a307e68ea9a08418a8db5efa27efd7985824b2c4",
        "Amber Cut"),
}
REVIEWED_CREATOR = "pixel_otter_0260"


def reviewed_regular_metadata(row, public_assets):
    """Historical title/creator from exact already verified asset map, else None."""
    if type(row) is not dict or row.get("kind") != "vector" or type(public_assets) is not dict:
        return None
    stem = row.get("stem")
    if type(stem) is not str or stem not in REVIEWED_ORIGINALS:
        return None
    png, profile, title = REVIEWED_ORIGINALS[stem]
    if (public_assets.get(stem + ".png"), public_assets.get(stem + ".pointify")) != (png, profile):
        return None
    return title, REVIEWED_CREATOR


REVIEWED_CREATOR_PATH = "docs/community-cursor-library/creators/pixel_otter_0260/README.md"
_BLOCK_START = "<!-- pointify-reviewed-original-trio:start -->\n\n"
_BLOCK_END = "\n\n<!-- pointify-reviewed-original-trio:end -->"
_RELEASE = "https://github.com/alroy214/Pointify/releases/download/community-cursor-library/"


def reviewed_current_stems(regular, public_assets):
    """Call only after complete trusted full manifest validation, never partial wake."""
    if (type(regular) is not dict or regular.get("complete") is not True
            or type(regular.get("rows")) is not list or type(public_assets) is not dict):
        raise ValueError("reviewed-creator-proof-incomplete")
    active, seen = set(), set()
    for entry in regular["rows"]:
        if type(entry) is not dict or type(entry.get("row")) is not dict:
            raise ValueError("reviewed-creator-proof-invalid")
        row = entry["row"]
        stem = row.get("stem")
        if type(stem) is not str:
            raise ValueError("reviewed-creator-proof-invalid")
        if stem not in REVIEWED_ORIGINALS:
            continue
        if (stem in seen or row.get("kind") != "vector"
                or entry.get("pngDigest") != public_assets.get(stem + ".png")
                or entry.get("profileDigest") != public_assets.get(stem + ".pointify")
                or not entry.get("pngDigest") or not entry.get("profileDigest")):
            raise ValueError("reviewed-creator-proof-invalid")
        seen.add(stem)
        if reviewed_regular_metadata(row, public_assets) is not None:
            active.add(stem)
    return frozenset(active)


def _historical_table(stems):
    if not stems:
        return "No cursors listed in this category yet."
    rows = [stem for stem in REVIEWED_ORIGINALS if stem in stems]
    def line(cells):
        return "| " + " | ".join(cells) + " |"
    titles = line(f"**[{REVIEWED_ORIGINALS[s][2]}](../../cursors/{s}.md)**" for s in rows)
    images = line(f'<a href="../../cursors/{s}.md"><img src="{_RELEASE}{s}.png" '
                  f'alt="{REVIEWED_ORIGINALS[s][2]} cursor" width="47" height="47"></a>' for s in rows)
    downloads = line(f"[Download]({_RELEASE}{s}.pointify)" for s in rows)
    return "\n".join((titles, line([":---:"] * len(rows)), images,
                      line(["`" + REVIEWED_CREATOR + "`"] * len(rows)), downloads))


def project_reviewed_creator(original, active):
    """Replace only an explicitly reserved exact historical block, preserving other bytes."""
    from itertools import combinations
    if type(active) is not frozenset or not active <= REVIEWED_ORIGINALS.keys():
        raise ValueError("reviewed-creator-proof-invalid")
    if original is None:
        if active:
            raise ValueError("reviewed-creator-page-missing")
        return None
    if type(original) is not str:
        raise ValueError("reviewed-creator-page-invalid")
    if _BLOCK_START not in original and _BLOCK_END not in original:
        if active or any(stem in original for stem in REVIEWED_ORIGINALS):
            raise ValueError("reviewed-creator-block-missing")
        return original
    if original.count(_BLOCK_START) != 1 or original.count(_BLOCK_END) != 1:
        raise ValueError("reviewed-creator-block-invalid")
    before, remaining = original.split(_BLOCK_START, 1)
    if _BLOCK_END not in remaining:
        raise ValueError("reviewed-creator-block-invalid")
    old, after = remaining.split(_BLOCK_END, 1)
    # Do not overwrite any hand-edited, unrelated or malformed content in the reserved block.
    allowed = {_historical_table(frozenset(subset)) for n in range(4)
               for subset in combinations(REVIEWED_ORIGINALS, n)}
    if old not in allowed or any(stem in before + after for stem in REVIEWED_ORIGINALS):
        raise ValueError("reviewed-creator-block-invalid")
    return before + _BLOCK_START + _historical_table(active) + _BLOCK_END + after


def historical_detail_page(stem):
    """Exact historical detail as reviewed in #744; never infer an edited page."""
    title = REVIEWED_ORIGINALS[stem][2]
    return "\n\n".join((f"# {title}", "Type: Regular",
        f"[`{REVIEWED_CREATOR}`](../creators/{REVIEWED_CREATOR}/)",
        f'<a href="{_RELEASE}{stem}.png"><img src="{_RELEASE}{stem}.png" alt="{title} cursor" width="260"></a>',
        f"[**Download image**]({_RELEASE}{stem}.png) · [**Download cursor profile**]({_RELEASE}{stem}.pointify)",
        "[Back to the cursor library](../README.md)")) + "\n"


if __name__ == "__main__":
    import unittest

    class ReviewedMetadataTest(unittest.TestCase):
        def test_exact_only(self):
            for stem, (png, profile, title) in REVIEWED_ORIGINALS.items():
                row = {"kind": "vector", "stem": stem}
                assets = {stem + ".png": png, stem + ".pointify": profile}
                self.assertEqual(reviewed_regular_metadata(row, assets), (title, REVIEWED_CREATOR))
                self.assertIsNone(reviewed_regular_metadata(row, None))
                self.assertIsNone(reviewed_regular_metadata(row, {stem + ".png": png}))
                self.assertIsNone(reviewed_regular_metadata(row, assets | {stem + ".png": "0" * 64}))
                self.assertIsNone(reviewed_regular_metadata(row, assets | {stem + ".pointify": "0" * 64}))
                self.assertIsNone(reviewed_regular_metadata(row | {"kind": "expert"}, assets))
                self.assertIsNone(reviewed_regular_metadata(row | {"stem": "cursor-" + "0" * 64}, assets))

        def test_reserved_creator_lifecycle(self):
            all_stems = frozenset(REVIEWED_ORIGINALS)
            assets = {s + suffix: digest for s, (png, profile, _) in REVIEWED_ORIGINALS.items()
                      for suffix, digest in ((".png", png), (".pointify", profile))}
            rows = [{"row": {"kind": "vector", "stem": s}, "pngDigest": png,
                     "profileDigest": profile} for s, (png, profile, _) in REVIEWED_ORIGINALS.items()]
            regular = {"complete": True, "rows": rows}
            prefix, suffix = "# Creator\n## Regular\n\n", "\n\n## Expert\nUnrelated exact bytes\n"
            original = prefix + _BLOCK_START + _historical_table(all_stems) + _BLOCK_END + suffix
            current = reviewed_current_stems(regular, assets)
            self.assertEqual(current, all_stems)
            self.assertEqual(project_reviewed_creator(original, current), original)
            active = reviewed_current_stems({"complete": True, "rows": rows[1:]}, assets)
            smaller = project_reviewed_creator(original, active)
            self.assertNotIn(rows[0]["row"]["stem"], smaller)
            self.assertTrue(smaller.startswith(prefix) and smaller.endswith(suffix))
            self.assertEqual(project_reviewed_creator(smaller, active), smaller)
            changed = rows[0] | {"pngDigest": "0" * 64}
            changed_assets = assets | {rows[0]["row"]["stem"] + ".png": "0" * 64}
            self.assertEqual(reviewed_current_stems({"complete": True, "rows": [changed] + rows[1:]}, changed_assets), active)
            self.assertEqual(project_reviewed_creator(smaller, all_stems), original)
            gone = project_reviewed_creator(original, frozenset())
            self.assertTrue(gone.endswith(suffix))
            self.assertNotIn("Mint Frame", gone)
            self.assertEqual(project_reviewed_creator(gone, frozenset()), gone)
            with self.assertRaises(ValueError):
                reviewed_current_stems({"complete": False, "rows": rows}, assets)
            with self.assertRaises(ValueError):
                project_reviewed_creator(original.replace("Mint Frame", "Unverified title"), active)
            with self.assertRaises(ValueError):
                project_reviewed_creator(original + rows[0]["row"]["stem"], active)
            with self.assertRaises(ValueError):
                project_reviewed_creator(None, active)

    unittest.main()
