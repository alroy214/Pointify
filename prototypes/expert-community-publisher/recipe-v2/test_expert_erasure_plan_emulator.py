"""Requires exact #159 dependencies on PYTHONPATH for the real lease proof."""
from dataclasses import replace
from hashlib import sha256
import json
import os
import unittest
from uuid import uuid4

from firestore_server import Firestore
from expert_erasure_plan import plan
import test_legacy_expert_attribution_emulator as fixture

try:
    from account_erasure import LEASE_SECONDS, PHASES, PREVIEW, Phase, Progress, VerifiedIdentity
    from erasure_identity import VerifiedErasureAuthentication
    from erasure_store import FirestoreErasureStore, _DEMO_PROJECT
except ImportError:
    FirestoreErasureStore = None


@unittest.skipUnless(FirestoreErasureStore and os.getenv("FIRESTORE_EMULATOR_HOST"),
                     "requires #159 stack and isolated Firestore emulator")
class ExpertDryPlanTests(unittest.TestCase):
    put = fixture.AttributionEmulatorTest.put
    seed = fixture.AttributionEmulatorTest.seed

    def setUp(self):
        from urllib.request import Request, urlopen
        host = os.environ["FIRESTORE_EMULATOR_HOST"]
        assert host.startswith("127.0.0.1:")
        self.db = Firestore(_DEMO_PROJECT, emulator=True)
        with urlopen(Request(f"http://{host}/emulator/v1/projects/{_DEMO_PROJECT}/databases/(default)/documents",
                             method="DELETE"), timeout=5):
            pass
        self.now = 1_799_999_999
        self.uid = "fixture_" + uuid4().hex
        self.original = (self.now - 60) * 1000
        self.operations = FirestoreErasureStore(self.db, demo=True, clock=lambda: self.now)
        token = VerifiedErasureAuthentication(
            VerifiedIdentity(self.uid, PREVIEW, True, self.now - 5), self.original)
        self.key = self.operations.start_verified(token, confirm=True)
        for phase in PHASES[1:PHASES.index(Phase.EXPERT_PENDING) + 1]:
            self.assertTrue(self.operations.save(self.claim(), Progress(phase=phase)))
        self.lease = self.claim()
        self.a, self.owner, self.job = self.seed(self.uid)
        self.b, _, self.neighbor_job = self.seed("unrelated_fixture")
        self.put(("expertV2PublicationCounts", self.owner), {"active": 1})
        self.put(("expertV2PublicFeed", "recent"), {"ids": [self.b, self.a]})

    def claim(self):
        return self.operations.claim(self.key, self.now, LEASE_SECONDS)

    def run_plan(self, lease=None, generation=None, previous=None):
        request = self.db.request
        seen = []
        def only_reads(method, suffix, body=None):
            self.assertIn(suffix, {":beginTransaction", ":batchGet", ":runQuery", ":rollback"})
            if suffix == ":beginTransaction":
                self.assertEqual(body, {"options": {"readOnly": {}}})
            if suffix == ":runQuery":
                self.assertNotIn("payload", str(body["structuredQuery"]["select"]))
            seen.append((suffix, body))
            return request(method, suffix, body)
        self.db.request = only_reads
        try:
            result = plan(self.db, self.operations, lease or self.lease,
                          original_generation=generation or self.original, previous_digest=previous)
        finally:
            self.db.request = request
        txs = {body["transaction"] for suffix, body in seen if suffix in {":batchGet", ":runQuery"}}
        self.assertLessEqual(len(txs), 1)
        return result

    def test_real_store_same_transaction_and_neighbor_preserved(self):
        p = self.run_plan()
        self.assertEqual((p.status, p.jobs, p.reviews, p.media, p.recent_removals, p.owner_count_removal),
                         ("dry_plan_only", 1, 1, 1, 1, True))
        self.assertEqual(self.run_plan(previous=p.digest), p)
        self.assertNotIn(self.b, str(p))
        self.assertNotIn(self.uid, str(p))
        feed, neighbor = self.db.transact(
            lambda tx: (self.db.read(tx, ("expertV2PublicFeed", "recent"),
                                     ("expertV2PublicMedia", self.b)), []), read_only=True)
        self.assertEqual(feed.fields["ids"], [self.b, self.a])
        self.assertEqual(neighbor.fields["status"], "published")

    def test_exact_feed_transition_preserves_neighbor_order_and_does_not_mutate_receipts(self):
        c, _, _ = self.seed("second_unrelated_fixture")
        self.put(("expertV2PublicFeed", "recent"), {"ids": [c, self.a, self.b]})
        p = self.run_plan()
        self.assertEqual(p.status, "dry_plan_only")
        self.assertEqual((p.survivor_count, p.recent_removals, p.owner_count_removal), (2, 1, True))
        expected = sha256(json.dumps([p.digest, [c, self.b]], separators=(",", ":")).encode()).hexdigest()
        self.assertEqual(p.successor_digest, expected)
        self.assertEqual(p.delete_blockers,
                         ("writer_quiescence_unproved", "no_atomic_retirement_receipt"))
        job, review, feed, count = self.db.transact(
            lambda tx: (self.db.read(tx, ("expertV2TrustedJobs", self.job),
                                     ("expertV2PrivateReviews", self.job), ("expertV2PublicFeed", "recent"),
                                     ("expertV2PublicationCounts", self.owner)), []), read_only=True)
        self.assertEqual(job.fields["publicationId"], self.a)
        self.assertEqual(review.fields["ownerUid"], self.uid)
        self.assertEqual(feed.fields["ids"], [c, self.a, self.b])
        self.assertEqual(count.fields["active"], 1)

    def test_reconciles_outside_recent_and_rejects_duplicate_or_bad_count(self):
        self.put(("expertV2PublicFeed", "recent"), {"ids": [self.b]})
        p = self.run_plan()
        self.assertEqual((p.media, p.recent_removals, p.survivor_count), (1, 0, 1))
        self.put(("expertV2PublicFeed", "recent"), {"ids": [self.b, self.b]})
        self.assertEqual(self.run_plan().status, "unsupported_feed_schema")
        self.put(("expertV2PublicFeed", "recent"), {"ids": [self.b]})
        self.put(("expertV2PublicationCounts", self.owner), {"active": 2})
        self.assertEqual(self.run_plan().status, "unreconciled_owner_count")

    def test_new_lease_generation_and_stale_feed_snapshot(self):
        p = self.run_plan()
        self.assertEqual(self.run_plan(generation=self.original + 1).status, "generation_mismatch")
        self.put(("expertV2PublicFeed", "recent"), {"ids": [self.a, self.b]})
        self.assertEqual(self.run_plan(previous=p.digest).status, "stale_snapshot")
        renewed = self.run_plan()
        self.now += LEASE_SECONDS
        self.assertEqual(self.run_plan().status, "lease_rejected")
        self.assertEqual(self.run_plan(lease=self.claim(), previous=renewed.digest).status, "stale_snapshot")

    def test_missing_trusted_attribution_and_wrong_progress_never_plan(self):
        bad = replace(self.lease, progress=Progress(phase=Phase.OWN_VECTORS))
        self.assertEqual(self.run_plan(lease=bad).status, "unsupported_progress")
        self.seed("unresolved_fixture", job=False)
        p = self.run_plan()
        self.assertEqual((p.status, p.digest, p.media), ("unresolved_public_ownership", None, 0))
