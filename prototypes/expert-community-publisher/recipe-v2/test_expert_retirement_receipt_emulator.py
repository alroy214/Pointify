"""Tests simulate already-stored evidence, never ship a receipt write path."""
from dataclasses import replace
import unittest

from expert_retirement_receipt import COLLECTION, TrustedPreflight, verify_retired
import test_expert_erasure_plan_emulator as fixture


@unittest.skipUnless(not getattr(fixture.ExpertDryPlanTests, "__unittest_skip__", False), "exact #159 demo required")
class RetirementReceiptTests(unittest.TestCase):
    setUp = fixture.ExpertDryPlanTests.setUp
    seed = fixture.ExpertDryPlanTests.seed
    put = fixture.ExpertDryPlanTests.put
    claim = fixture.ExpertDryPlanTests.claim
    run_plan = fixture.ExpertDryPlanTests.run_plan

    def setup_receipt(self):
        self.assertTrue(self.operations.save(self.lease, fixture.Progress(phase=fixture.Phase.EXPERT_PUBLIC)))
        self.lease = self.claim()
        plan = self.run_plan()
        self.assertEqual(plan.status, "dry_plan_only")
        self.preflight = TrustedPreflight(plan.digest, plan.successor_digest, plan.attribution_digest)
        job, review = self.db.transact(
            lambda tx: (self.db.read(tx, ("expertV2TrustedJobs", self.job),
                                     ("expertV2PrivateReviews", self.job)), []), read_only=True)
        return dict(schema=1, operation=self.key, generation=self.original, snapshot=plan.digest,
                    successor=plan.successor_digest, ancestry=plan.attribution_digest,
                    published=[dict(job=self.job, jobVersion=job.version, reviewVersion=review.version)])

    def synthesize_retired(self):
        self.db.request("POST", ":commit", {"writes": [
            {"delete": self.db.path(("expertV2PublicMedia", self.a))},
            {"delete": self.db.path(("expertV2PublicationCounts", self.owner))},
            self.db.write(("expertV2PublicFeed", "recent"), {"ids": [self.b]}),
        ]})

    def verify(self, preflight=None, generation=None):
        request = self.db.request
        transactions = set()
        def only_reads(method, suffix, body=None):
            self.assertIn(suffix, {":beginTransaction", ":batchGet", ":rollback"})
            if suffix == ":beginTransaction":
                self.assertEqual(body, {"options": {"readOnly": {}}})
            if suffix == ":batchGet":
                transactions.add(body["transaction"])
                self.assertNotIn("payload", body.get("mask", {}).get("fieldPaths", []))
            return request(method, suffix, body)
        self.db.request = only_reads
        try:
            result = verify_retired(self.db, self.operations, self.lease,
                                    original_generation=generation or self.original,
                                    preflight=preflight or self.preflight)
        finally:
            self.db.request = request
        self.assertLessEqual(len(transactions), 1)
        return result

    def test_absence_does_not_prove_retirement_then_exact_typed_receipt_does(self):
        receipt = self.setup_receipt()
        self.synthesize_retired()
        self.assertEqual(self.verify(), "retirement_unproven")
        self.put((COLLECTION, self.key), receipt)
        self.assertEqual(self.verify(), "typed_retirement_evidence")
        self.now += fixture.LEASE_SECONDS
        self.assertEqual(self.verify(), "lease_rejected")
        self.lease = self.claim()
        self.assertEqual(self.verify(), "typed_retirement_evidence")
        self.assertEqual(self.verify(generation=self.original + 1), "generation_mismatch")

    def test_present_projection_or_rewritten_receipts_are_not_retired(self):
        receipt = self.setup_receipt()
        self.put((COLLECTION, self.key), receipt)
        self.assertEqual(self.verify(), "owner_count_remains")
        self.synthesize_retired()
        self.put(("expertV2PublicFeed", "recent"), {"ids": [self.b, self.a]})
        self.assertEqual(self.verify(), "public_projection_remains")
        self.put(("expertV2PublicFeed", "recent"), {"ids": [self.b]})
        self.put(("expertV2PrivateReviews", self.job), {"ownerUid": self.uid})
        self.assertEqual(self.verify(), "attribution_changed")

    def test_unknown_schema_or_neighbor_or_wrong_digest_are_rejected(self):
        receipt = self.setup_receipt()
        self.synthesize_retired()
        for corrupt in (receipt | {"schema": True}, receipt | {"schema": 2}, receipt | {"published": []},
                        receipt | {"published": [receipt["published"][0] | {"job": self.neighbor_job}]},
                        receipt | {"successor": "a" * 64}):
            self.put((COLLECTION, self.key), corrupt)
            self.assertEqual(self.verify(), "invalid_retirement_receipt")
        self.put((COLLECTION, self.key), receipt)
        self.assertEqual(self.verify(preflight=replace(self.preflight, ancestry="b" * 64)),
                         "invalid_retirement_receipt")
