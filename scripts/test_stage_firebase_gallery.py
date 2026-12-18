import unittest

from stage_firebase_gallery import BEGIN, END, stage


class StageGalleryTest(unittest.TestCase):
    def test_keeps_featured_and_no_unverified_community_links(self):
        sample = ("### Featured cursors\n| **Neon Edge** | **Amethyst** | **Phantom** |\n"
                  + BEGIN + "\n[previous](https://example.invalid)\n" + END + "\nrest")
        latest = [{"kind": "expert", "id": "opaque", "publishedAt": "2026-12-18T00:00:00Z"}]
        result = stage(sample, latest)
        self.assertEqual(len(result["featured"]), 3)
        self.assertEqual(result["community"], latest)
        self.assertFalse(result["guestLinksReady"])
        self.assertNotIn("opaque", result["readme"])
        self.assertNotIn("example.invalid", result["readme"])
        self.assertEqual(result["readme"], sample.replace("[previous](https://example.invalid)\n", ""))
