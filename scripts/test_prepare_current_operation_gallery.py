"""Offline event prepare fixture: authoritative state wins and never writes output."""
import unittest
from unittest.mock import patch

from firebase_gallery_catalog import Unavailable
from firestore_server import Document
from prepare_current_operation_gallery import prepare_current_operation_gallery
from stage_firebase_gallery import BEGIN, END
from test_gallery_operation_handoff import MEDIA, OP, UID, Snapshot

INPUT = BEGIN + "\n" + END
CUTOFF = "2026-12-19T01:00:00Z"
CANDIDATE = {"sourceId": MEDIA, "ownerUid": UID, "publishedAt": "2026-12-19T00:00:00Z"}


def snapshot():
    db = Snapshot()
    db.rows[("config", "communityGallery")] = Document("config", {"enabled": True})
    return db


class EventPreparationTest(unittest.TestCase):
    def test_hidden_target_not_emitted_even_with_stale_listing(self):
        db = snapshot()
        with patch("stage_github_gallery.stage"), patch(
            "stage_github_gallery.read_verified_sources", return_value=([], [CANDIDATE], True, True)
        ), patch("stage_github_gallery.package_selected_profile") as package:
            with self.assertRaises(Unavailable):
                prepare_current_operation_gallery(db, INPUT, opaque_operation=OP, cutoff=CUTOFF, review_enabled=True)
        package.assert_not_called()

    def test_stale_receipt_stops_before_source_list(self):
        db = snapshot()
        key = ("expertV2PublicMedia", MEDIA)
        db.rows[key] = Document("later", db.rows[key].fields)
        with patch("stage_github_gallery.stage"), patch("stage_github_gallery.read_verified_sources") as source:
            with self.assertRaises(Unavailable):
                prepare_current_operation_gallery(db, INPUT, opaque_operation=OP, cutoff=CUTOFF, review_enabled=True)
        source.assert_not_called()

    def test_restore_uses_same_transaction_current_existing_packager(self):
        db = snapshot()
        for key in (("communityGalleryOperations", OP), ("communityGalleryOperationAuthority", OP)):
            fields = db.rows[key].fields
            db.rows[key] = Document("version-1", fields | {"action": "restore"})
        key = ("expertV2PublicMedia", MEDIA)
        db.rows[key] = Document("version-1", db.rows[key].fields | {"publicationVisibility": "visible"})
        with patch("stage_github_gallery.stage"), patch("stage_github_gallery.read_verified_sources") as source, patch(
            "stage_github_gallery.package_selected_profile", return_value=b"verified-profile"
        ) as pack, patch("stage_github_gallery.preview_png", return_value=b"verified-preview"), patch(
            "stage_github_gallery.cursor_caption", return_value="Expert"
        ):
            source.return_value = [], [CANDIDATE], True, True
            # The unguarded helper internally validates live owner visibility.
            with patch("prepare_current_operation_gallery._visible", return_value=True):
                result = prepare_current_operation_gallery(db, INPUT, opaque_operation=OP, cutoff=CUTOFF,
                                                                  review_enabled=True)
        self.assertEqual(source.call_args.args[1], pack.call_args.args[1])
        self.assertEqual(len(result), 3)
        self.assertIn(b"verified-preview", result.values())


if __name__ == "__main__":
    unittest.main()
