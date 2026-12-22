"""Exact synthetic proof for optional Preview Expert credit materialization."""
from base64 import b64decode
from hashlib import sha256
from types import SimpleNamespace
import unittest

from firebase_gallery_projection import _existing_expert_credit

OWNER = "fixture_owner"
CANONICAL = "a" * 64
OPAQUE = "b" * 64
MOMENT = "2026-12-21T12:00:00.000000000Z"
PNG = b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jDlQAAAAASUVORK5CYII=")
DIGEST = sha256(PNG).hexdigest()


class CreditProjectionTest(unittest.TestCase):
    def setUp(self):
        self.asset = {"schema": 1, "publicationId": CANONICAL, "payload": PNG, "sha256": DIGEST,
                      "mime": "image/png", "hotspotX": 0, "hotspotY": 0}
        self.proof = {"schema": 1, "sourceId": CANONICAL, "ownerUid": OWNER, "generation": 4,
                      "publishedAt": SimpleNamespace(value=MOMENT), "guestAssetReadEnabled": True}
        self.source = self.asset | {
            "ownerKey": sha256(OWNER.encode()).hexdigest(), "publishedAt": self.proof["publishedAt"],
            "status": "published", "publicArtworkTitle": "Fixture title",
            "publicCreatorHandle": "@pixel_otter_0260", "publicCreditGeneration": 4,
        }

    def resolve(self):
        def read(tx, *paths, require_complete):
            self.assertIs(tx, self)
            self.assertTrue(require_complete)
            self.assertEqual(paths, (
                ("communityGalleryExpertAssets", OPAQUE),
                ("communityGalleryExpertAssetBindings", OPAQUE),
                ("expertV2PublicMedia", CANONICAL),
            ))
            return tuple(SimpleNamespace(fields=fields) if fields else None
                         for fields in (self.asset, self.proof, self.source))

        return _existing_expert_credit(
            SimpleNamespace(read=read), self, OPAQUE, {"ownerUid": OWNER, "sourceId": CANONICAL, "publishedAt": MOMENT}
        )

    def test_only_exact_public_credit_fields(self):
        self.assertEqual(self.resolve(), {"schema": 1, "publicationId": CANONICAL, "sha256": DIGEST,
                                         "title": "Fixture title", "creator": "@pixel_otter_0260"})

    def test_description_requires_explicit_canonical_public_field(self):
        self.source["description"] = "Do not publish a private field"
        self.assertNotIn("description", self.resolve())
        self.source["publicArtworkDescription"] = "Approved artwork description"
        described = self.resolve()
        self.assertEqual(described["schema"], 2)
        self.assertEqual(described["description"], "Approved artwork description")
        self.source["publicArtworkDescription"] = "Invalid\u202edescription"
        self.assertNotIn("description", self.resolve())

    def test_legacy_missing_exact_asset_hidden_or_reincarnated_stays_uncredited(self):
        snapshot = dict(self.source)
        for altered in ({"publicArtworkTitle": None}, {"publicationVisibility": "hidden"},
                        {"publicCreditGeneration": 3}, {"sha256": "f" * 64}):
            with self.subTest(altered=altered):
                self.source = snapshot | altered
                self.assertIsNone(self.resolve())
        self.source = snapshot
        self.asset = None
        self.assertIsNone(self.resolve())


if __name__ == "__main__":
    unittest.main()
