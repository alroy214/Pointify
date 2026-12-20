import unittest
from hashlib import sha256

from compose_active_preview import ANCHOR, compose


class ComposeTest(unittest.TestCase):
    before = b"rules_version = '2';\nservice cloud.firestore {\n" + ANCHOR + b"  }\n}\n"
    fragment = b"match /regularGalleryHeads/{id} { allow read: if false; }\n"

    def test_exact_single_insertion_preserves_every_baseline_byte(self):
        offset = self.before.index(ANCHOR) + len(ANCHOR)
        expected = self.before[:offset] + b"\n" + self.fragment + b"\n" + self.before[offset:]
        self.assertEqual(compose(
            self.before, self.fragment, baseline_sha=sha256(self.before).hexdigest(),
        ), expected)

    def test_stale_baseline_fails_closed(self):
        with self.assertRaisesRegex(ValueError, "baseline changed"):
            compose(self.before + b"\n", self.fragment, baseline_sha=sha256(self.before).hexdigest())

    def test_duplicate_scope_and_preexisting_private_paths_rejected(self):
        for before in (self.before + ANCHOR, self.before + b"regularGalleryOperations"):
            with self.subTest(before=before), self.assertRaisesRegex(ValueError, "Unexpected"):
                compose(before, self.fragment, baseline_sha=sha256(before).hexdigest())


if __name__ == "__main__":
    unittest.main()
