"""Synthetic Firestore acceptance for only the Expert coverage precheck."""
from hashlib import sha256
import unittest

import test_legacy_expert_attribution_emulator as fixture
from expert_erasure_inventory import precheck


class ExpertCoverageTest(unittest.TestCase):
    setUp = fixture.AttributionEmulatorTest.setUp
    put = fixture.AttributionEmulatorTest.put
    seed = fixture.AttributionEmulatorTest.seed
    remove = fixture.AttributionEmulatorTest.remove

    def inspect(self):
        request = self.db.request
        def protected(method, suffix, body=None):
            self.assertIn(suffix, {":beginTransaction", ":batchGet", ":runQuery", ":rollback"})
            if suffix == ":beginTransaction":
                self.assertEqual(body, {"options": {"readOnly": {}}})
            if suffix == ":batchGet":
                self.assertNotIn("payload", body["mask"]["fieldPaths"])
            if suffix == ":runQuery":
                self.assertLessEqual(body["structuredQuery"]["limit"], 26)
                self.assertNotIn("payload", str(body["structuredQuery"]["select"]))
            return request(method, suffix, body)
        self.db.request = protected
        try:
            return precheck(self.db, "fixture_a")
        finally:
            self.db.request = request

    def test_only_subject_paths_and_feed_membership(self):
        a, owner, job = self.seed()
        b, neighbor, _ = self.seed("fixture_b")
        self.put(("expertV2PublicationCounts", owner), {"active": 1})
        self.put(("expertV2PublicationCounts", neighbor), {"active": 1})
        self.put(("expertV2PublicFeed", "recent"), {"ids": [b, a]})
        p = self.inspect()
        self.assertEqual((p.status, p.jobs, p.reviews, p.media, p.recent, p.count_present),
                         ("covered_snapshot", (job,), (job,), (a,), (a,), True))
        self.assertNotIn(b, str(p))

    def test_unresolved_attribution_blocks_even_when_public_claims_other_owner(self):
        self.seed(job=False, public_overrides={"ownerKey": sha256(b"fixture_b").hexdigest()})
        p = self.inspect()
        self.assertEqual(p.status, "unresolved_public_ownership")
        self.assertEqual((p.jobs, p.reviews, p.media), ((), (), ()))

    def test_partial_page_is_not_certified(self):
        for i in range(26):
            self.put(("expertV2TrustedJobs", str(i)), {"status": "queued"})
        self.assertEqual(self.inspect().status, "partial_inventory")

    def test_auxiliary_references_and_count_must_reconcile(self):
        a, owner, _ = self.seed()
        self.assertEqual(self.inspect().status, "unreconciled_owner_count")
        self.put(("expertV2PublicationCounts", owner), {"active": 1})
        self.put(("expertV2PublicFeed", "recent"), {"ids": [a, "a" * 64]})
        self.assertEqual(self.inspect().status, "unresolved_feed_reference")

    def test_published_job_missing_media_and_wrong_private_owner_fail_closed(self):
        a, _, _ = self.seed()
        self.remove(("expertV2PublicMedia", a))
        self.assertEqual(self.inspect().status, "missing_job_media")
        self.seed(review_overrides={"ownerUid": "fixture_b"})
        self.assertEqual(self.inspect().status, "unverified_review_owner")
