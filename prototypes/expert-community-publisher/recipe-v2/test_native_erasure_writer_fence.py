"""Trusted Firebase writer guard regression; no network or real account."""
import unittest
from datetime import datetime, timedelta, timezone
from hashlib import sha256
from io import BytesIO
from types import SimpleNamespace

from PIL import Image
from firestore_claim import claim_render
from firestore_server import Timestamp, native_erasure_operation_path, native_erasure_row_is_absent, native_erasure_writer_paths
from pointify_recipe_worker import _finish
from publication_gateway import Denied, _publish
from test_expert_account_visibility import MemoryFirestore
from test_validate_recipe import sample

UID = "fixture-owner"
PEER = "fixture-neighbor"
JOB = "a" * 64
NOW = datetime(2026, 12, 14, 16, 0, tzinfo=timezone.utc)


class NativeWriterFenceTest(unittest.TestCase):
    fence_index = 0
    def setUp(self):
        self.db = MemoryFirestore()
        self.marker = "/".join(native_erasure_writer_paths(UID)[self.fence_index])
        self.db.rows[self.marker] = dict(state="requested")

    def test_queued_and_claimed_quota_writes_stop_at_exact_owner(self):
        for primary in (True, False):
            before = dict(self.db.rows)
            with self.assertRaises(PermissionError):
                claim_render(self.db, uid=UID, job_id=JOB, raw_recipe=sample(), now=NOW,
                             verified_email=True, primary_available=primary, backup_ready=False)
            self.assertEqual(self.db.rows, before)
        self.assertIn(self.marker, self.db.transaction_reads)
        peer = claim_render(self.db, uid=PEER, job_id=JOB, raw_recipe=sample(), now=NOW,
                            verified_email=True, primary_available=True, backup_ready=False)
        self.assertIsNotNone(peer.reservation)

    def test_worker_result_cannot_resurrect_review_after_request(self):
        owner = sha256(UID.encode()).hexdigest()
        job = f"expertV2TrustedJobs/{owner}-{JOB}"
        self.db.rows[job] = dict(status="claimed", provider="primary", generation=1,
                                 expiresAt=int((NOW+timedelta(minutes=1)).timestamp()))
        image = BytesIO()
        Image.new("RGBA", (18, 18)).save(image, format="PNG")
        rendered = SimpleNamespace(payload=image.getvalue(), hotspot_x=0.5, hotspot_y=0.5)
        before = dict(self.db.rows)
        with self.assertRaises(PermissionError):
            _finish(self.db, UID, JOB, "primary", 1, ("fixture-slot", "version"), rendered, False, lambda: NOW)
        self.assertEqual(self.db.rows, before)
        self.assertIn(self.marker, self.db.transaction_reads)

    def test_publish_and_recent_feed_stay_unchanged(self):
        owner = sha256(UID.encode()).hexdigest()
        identifier = f"{owner}-{JOB}"
        data = b"isolated-publication"
        review = sha256(data).hexdigest()
        self.db.rows["expertV2TrustedJobs/" + identifier] = dict(owner=owner, status="ready", reviewSha256=review)
        self.db.rows["expertV2PrivateReviews/" + identifier] = dict(
            ownerUid=UID, payload=data, sha256=review, mime="image/png", hotspotX=.1, hotspotY=.2,
            createdAt=Timestamp("2026-12-14T15:59:00Z"),
        )
        self.db.rows["expertV2PublicFeed/recent"] = dict(ids=["b" * 64])
        before = dict(self.db.rows)
        with self.assertRaises(Denied):
            _publish(self.db, UID, JOB, review, lambda: NOW)
        self.assertIn(self.marker, self.db.transaction_reads)
        self.assertEqual(self.db.rows, before)

    def test_ambiguous_read_does_not_open_writer(self):
        for malformed in ([], [{"missing":"neighbor"}], [{"missing":self.marker},{"missing":self.marker}],
                          [{"missing":self.marker},{"found":{"name":self.marker}}]):
            self.assertFalse(native_erasure_row_is_absent(malformed, self.marker))
        self.assertTrue(native_erasure_row_is_absent([{"missing":self.marker}], self.marker))


class UpperOperationFenceTest(NativeWriterFenceTest):
    fence_index = 1


class LowerOwnerFenceTest(NativeWriterFenceTest):
    fence_index = 2


class UpperOwnerFenceTest(NativeWriterFenceTest):
    fence_index = 3
