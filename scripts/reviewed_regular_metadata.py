"""Exact reviewed original Regular metadata; not general owner attribution.

The three historical native vector titles and public creator were independently
verified from the same owner-scoped source and exact release bytes before this
review. Bind only those exact stems and BOTH SHA-256 values. The protected proof
must precede rendering; a file name or untrusted client data alone is insufficient.
New markers require an authoritative current public title/creator projection bound
to revision and consent, not additional guessed names or this historical map.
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

    unittest.main()
