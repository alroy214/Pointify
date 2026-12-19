from hashlib import sha256
from io import BytesIO
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from PIL import Image
from firebase_gallery_expert_asset import build_expert_guest_asset
from firebase_gallery_sources import PREFIX
from firebase_gallery_catalog import Unavailable
from firestore_server import Timestamp


class ExpertGuestAssetTest(unittest.TestCase):
    def setUp(self):
        image = BytesIO()
        fixture = Image.new("RGBA", (2, 2))
        fixture.putpixel((1, 1), (0, 0, 0, 255))
        fixture.save(image, "PNG")
        self.payload = image.getvalue()
        self.binding = dict(kind="expert", sourceId="a" * 64, ownerUid="fixture",
                            publishedAt="2026-01-01T00:00:00Z")
        self.row = dict(status="published", ownerKey=sha256(b"fixture").hexdigest(),
                        publishedAt=Timestamp(self.binding["publishedAt"]),
                        mime="image/png", hotspotX=0, hotspotY=.25,
                        sha256=sha256(self.payload).hexdigest(), payload=self.payload)
        self.calls = []
        self.db = SimpleNamespace(prefix=PREFIX, read=self.read)

    def read(self, tx, path, *, mask):
        self.calls.append((tx, path, mask))
        return (SimpleNamespace(fields={key: self.row[key] for key in mask if key in self.row}),)

    def test_no_private_fields_and_same_original_png_and_id_after_republish(self):
        with patch("firebase_gallery_expert_asset._visible", return_value=True):
            exact = build_expert_guest_asset(self.db, "txn", self.binding)
            self.row["publicationVisibility"] = "hidden"
            with self.assertRaises(Unavailable):
                build_expert_guest_asset(self.db, "txn", self.binding)
            self.row["publicationVisibility"] = "visible"
            reopened = build_expert_guest_asset(self.db, "txn", self.binding)
        self.assertEqual(exact, reopened)
        self.assertEqual(exact["payload"], self.payload)
        self.assertEqual(exact["publicationId"], self.binding["sourceId"])
        self.assertNotIn("ownerKey", exact)
        self.assertNotIn("ownerUid", exact)
        self.assertTrue(all(call[0] == "txn" and call[1] == (
            "expertV2PublicMedia", self.binding["sourceId"]) for call in self.calls))

    def test_account_denial_never_reads_bytes_and_malformed_record_is_refused(self):
        with patch("firebase_gallery_expert_asset._visible", return_value=False):
            with self.assertRaises(Unavailable):
                build_expert_guest_asset(self.db, "txn", self.binding)
        self.assertEqual(self.calls, [])
        with patch("firebase_gallery_expert_asset._visible", return_value=True):
            self.row["sha256"] = "b" * 64
            with self.assertRaises(Unavailable):
                build_expert_guest_asset(self.db, "txn", self.binding)
