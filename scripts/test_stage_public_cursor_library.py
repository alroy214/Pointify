"""Offline private full-library staging and independent release proof."""
from hashlib import sha256
import json
import unittest

from firebase_gallery_catalog import Unavailable
from firestore_server import Document
from stage_public_cursor_library import stage_cursor_library
from test_firebase_library_exact_top import CUTOFF, TX, UID, populated


def stage(db):
    return stage_cursor_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)


class LibraryStageTests(unittest.TestCase):
    def test_manifest_lists_every_exact_pair_and_no_private_fields_or_media(self):
        db, _, _, expected = populated()
        staged = stage(db)
        self.assertEqual(1, db.read_transactions)
        self.assertNotIn(TX.encode(), staged.manifest)
        self.assertNotIn(UID.encode(), staged.manifest)
        manifest = json.loads(staged.manifest)
        self.assertEqual({"schema", "revision", "assets"}, manifest.keys())
        self.assertEqual(8, len(manifest["assets"]))
        found = []
        for row in manifest["assets"]:
            self.assertEqual({"file", "bytes", "sha256"}, row.keys())
            payload = staged.asset(row["file"], sha256_digest=row["sha256"])
            self.assertEqual(row["bytes"], len(payload))
            self.assertEqual(row["sha256"], sha256(payload).hexdigest())
            if row["file"].endswith(".png"):
                found.append(payload)
        self.assertEqual(set(expected), set(found))
        with self.assertRaises(Unavailable):
            staged.asset(manifest["assets"][0]["file"], sha256_digest="f" * 64)
        with self.assertRaises(Unavailable):
            staged.asset("../README.md", sha256_digest="f" * 64)

    def test_mixed_pages_require_independent_complete_asset_evidence(self):
        db, _, _, _ = populated()
        staged = stage(db)
        # Synthetic confirmation fixture only, not a live upload/readback.
        receipt = {asset["file"]: asset["sha256"] for asset in json.loads(staged.manifest)["assets"]}
        calls = []

        def renderer(**inputs):
            calls.append(inputs)
            return "renderer-output"

        def render():
            return staged.render(render_library=renderer, confirmed_release_digests=receipt, previous_stems=frozenset())

        self.assertEqual("renderer-output", render())
        self.assertEqual(2, len(calls[0]["regular"]["rows"]))
        self.assertEqual(2, len(calls[0]["expert"]["rows"]))
        self.assertEqual(calls[0]["regular"]["revision"], calls[0]["expert"]["revision"])
        receipt.pop(next(iter(receipt)))
        with self.assertRaises(Unavailable):
            render()
        self.assertEqual(1, len(calls))

    def test_committed_catalog_keeps_undated_expert_pair(self):
        db, first, _, expected = populated()
        row = db.rows[first]
        db.rows[first] = Document(row.version, {k: v for k, v in row.fields.items() if k != "publishedAt"})
        staged = stage_cursor_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
                                      expert_guest_read=lambda _ident: expected[0])
        revision = json.loads(staged.manifest)["revision"]
        expert = staged.catalog(revision=revision)["expert"]
        self.assertEqual(2, len(expert["rows"]))
        undated = expert["rows"][-1]
        self.assertIsNone(undated["row"]["publishedAt"])
        self.assertEqual(expected[0], staged.asset(undated["row"]["stem"] + ".png",
                                                   sha256_digest=undated["pngDigest"]))

    def test_missing_older_regular_stages_nothing(self):
        db, _, _, expected = populated()
        oldest, = (key[1] for key, value in db.rows.items() if key[0] == "regularGalleryCanonicalPng"
                   and value.fields["png"] == expected[-1])
        del db.rows[("regularGalleryCanonicalProfile", oldest)]
        observed = []
        with self.assertRaisesRegex(Unavailable, "regular-canonical-proof-unavailable"):
            stage_cursor_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
                                 note=lambda *fields: observed.append(fields))
        self.assertIn(("transaction-open",), observed)
        self.assertIn(("regular-exact-asset",), observed)
        self.assertEqual((None, "original-unavailable"), observed[-1])
