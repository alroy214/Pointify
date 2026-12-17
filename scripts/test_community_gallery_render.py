import unittest

from community_gallery_render import BEGIN, END, EXPERT_ORIGIN, render


def links(identifier):
    return EXPERT_ORIGIN + "public/" + identifier, EXPERT_ORIGIN + "gallery-download/" + identifier


class GalleryRenderTest(unittest.TestCase):
    def setUp(self):
        self.before = "Featured designs untouched\n" + BEGIN
        self.after = END + "\nGetting started untouched\n"
        self.original = self.before + "\nold selection\n" + self.after

    def test_non_gallery_content_unchanged_and_render_is_idempotent(self):
        rows = [links("b" * 64), links("a" * 64)]
        result = render(self.original, rows)
        self.assertTrue(result.startswith(self.before + "\n"))
        self.assertTrue(result.endswith(self.after))
        self.assertLess(result.index(rows[0][0]), result.index(rows[1][0]))
        self.assertEqual(result, render(result, rows))

    def test_empty_removes_previous_links_unavailable_is_not_empty(self):
        self.assertNotIn(EXPERT_ORIGIN, render(render(self.original, [links("a" * 64)]), []))
        with self.assertRaises(ValueError):
            render(self.original, None)

    def test_ambiguous_boundaries_and_invalid_pairs_rejected(self):
        pair = links("a" * 64)
        with self.assertRaises(ValueError):
            render(self.original + BEGIN, [])
        for rows in [
            [pair, pair], [(pair[0] + "?qs=1", pair[1])],
            [(pair[0], links("b" * 64)[1])], [("https://example.com/" + "a" * 64, pair[1])],
        ]:
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                render(self.original, rows)
