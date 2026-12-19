from hashlib import sha256
from io import BytesIO
import unittest
from unittest.mock import Mock

from PIL import Image
from firebase_gallery_catalog import Unavailable
from firebase_gallery_expert_fixture_writer import reconcile_expert_fixture
from firebase_gallery_projection import token
from firebase_gallery_sources import PREFIX
from firestore_server import Document, Firestore, Timestamp, decode_fields, native_erasure_operation_path
from materialize_firebase_gallery import APPLY_GATE, PROJECT, run


class FixtureDatabase:
    isolated_fixture = True
    prefix = PREFIX
    txn = "same-fixture-transaction"
    version = "2026-01-02T02:00:00Z"

    def __init__(self):
        self.rows = {}
        self.commits = []
        self.pending_reads = []

    def path(self, parts):
        return self.prefix + "/" + "/".join(parts)

    def seed(self, path, data):
        self.rows[self.path(path)] = Document(self.version, data)

    def read(self, tx, *paths, require_complete=False):
        assert tx == self.txn and require_complete is True and len(set(paths)) == len(paths) == 15
        self.pending_reads.append((tx, paths))
        return [self.rows.get(self.path(path)) for path in paths]

    def write(self, *args, **kwargs):
        return Firestore.write(self, *args, **kwargs)

    def transact(self, callback, *, read_only):
        result, writes = callback(self.txn)
        if read_only:
            assert not writes
        else:
            self.commits.append(writes)
            for write in writes:
                if "delete" in write:
                    self.rows.pop(write["delete"])
                else:
                    row = write["update"]
                    self.rows[row["name"]] = Document(self.version, decode_fields(row["fields"]))
        return result


class ExactFixtureWriterTest(unittest.TestCase):
    def setUp(self):
        self.db = FixtureDatabase()
        image = Image.new("RGBA", (2, 2))
        image.putpixel((1, 1), (200, 30, 20, 255))
        raw = BytesIO()
        image.save(raw, "PNG")
        original = raw.getvalue()
        owner, publication = "synthetic-fixture", "a" * 64
        at = Timestamp("2026-01-01T00:00:00Z")
        opaque = token("expert", publication, at.value)
        self.permit = {"schema": 1, "approvedSynthetic": True, "opaqueId": opaque, "ownerUid": owner,
                       "publicationId": publication, "sha256": sha256(original).hexdigest(), "generation": 1234}
        self.source = ("expertV2PublicMedia", publication)
        self.asset = ("communityGalleryExpertAssets", opaque)
        self.binding = ("communityGalleryExpertAssetBindings", opaque)
        self.sibling = ("communityGalleryExpertAssets", "b" * 64)
        self.source_fields = {
            "status": "published", "ownerKey": sha256(owner.encode()).hexdigest(),
            "payload": original, "mime": "image/png", "sha256": self.permit["sha256"],
            "hotspotX": 0, "hotspotY": .25, "publishedAt": at,
        }
        self.db.seed(self.source, self.source_fields)
        self.db.seed(self.sibling, {"unrelated": True})
        self.db.seed(("config", "community"), {"enabled": True, "publicReadEnabled": True})
        self.db.seed(("config", "communityGallery"), {"enabled": True})
        self.db.seed(("config", "expertRecipeQueue"), {"enabled": True})
        self.db.seed(("communityAccountErasureAccountGenerations", owner), {"createdAtMs": 1234})
        self.db.seed(("communityGalleryBindings", opaque),
                     {"kind": "expert", "sourceId": publication, "ownerUid": owner, "publishedAt": at})

    def apply(self):
        return reconcile_expert_fixture(self.db, self.permit, apply=True)

    def test_dry_run_then_atomic_activate_disable_and_same_receipt_restore(self):
        draft = reconcile_expert_fixture(self.db, self.permit)
        self.assertEqual(draft, {"eligible": True, "wouldWrite": 2, "applied": False})
        self.assertEqual(self.db.commits, [])
        self.assertEqual(self.apply()["wouldWrite"], 2)
        first = self.db.rows[self.db.path(self.asset)]
        private = self.db.rows[self.db.path(self.binding)].fields
        self.assertEqual(first.fields["payload"], self.source_fields["payload"])
        self.assertEqual(private["guestAssetReadEnabled"], True)
        self.assertEqual(private["generation"], 1234)
        self.assertEqual(self.apply()["wouldWrite"], 0)
        self.db.seed(self.source, self.source_fields | {"publicationVisibility": "hidden"})
        self.assertEqual(self.apply()["wouldWrite"], 2)
        self.assertNotIn(self.db.path(self.asset), self.db.rows)
        self.assertNotIn(self.db.path(self.binding), self.db.rows)
        self.assertIn(self.db.path(self.sibling), self.db.rows)
        self.db.seed(self.source, self.source_fields | {"publicationVisibility": "visible"})
        self.assertEqual(self.apply()["wouldWrite"], 2)
        self.assertEqual(self.db.rows[self.db.path(self.asset)], first)

    def test_both_fences_retire_and_untrusted_canonical_changes_do_not_commit(self):
        self.apply()
        _, key = native_erasure_operation_path(self.permit["ownerUid"])
        for spelling in (key, key.upper()):
            fence = ("communityAccountErasureOwnerFences", spelling)
            self.db.seed(fence, {"state": "preparing"})
            self.assertFalse(self.apply()["eligible"])
            self.db.rows.pop(self.db.path(fence))
            self.assertTrue(self.apply()["eligible"])
        old = self.db.rows.copy()
        commits = self.db.commits.copy()
        self.db.seed(self.source, self.source_fields | {"sha256": "b" * 64})
        with self.assertRaises(Unavailable):
            self.apply()
        self.assertEqual(self.db.commits, commits)
        self.assertEqual(self.db.rows[self.db.path(self.asset)], old[self.db.path(self.asset)])
        self.db.seed(("config", "communityGallery"), {"enabled": False})
        self.assertFalse(self.apply()["eligible"])
        self.assertNotIn(self.db.path(self.binding), self.db.rows)

    def test_operator_explicit_apply_or_invalid_receipt_is_blocked_before_adc(self):
        adc, firestore = Mock(), Mock()
        env = {"GOOGLE_CLOUD_PROJECT": PROJECT, APPLY_GATE: "1"}
        with self.assertRaises(ValueError):
            run(PROJECT, apply=True, env=env, adc=adc, firestore=firestore, expert_fixture=self.permit)
        with self.assertRaises(Unavailable):
            run(PROJECT, apply=False, env=env, adc=adc, firestore=firestore,
                expert_fixture=self.permit | {"approvedSynthetic": False})
        adc.assert_not_called()
        firestore.assert_not_called()
        unapproved = Mock(prefix=PREFIX, isolated_fixture=False)
        with self.assertRaises(Unavailable):
            reconcile_expert_fixture(unapproved, self.permit, apply=True)
        unapproved.transact.assert_not_called()
