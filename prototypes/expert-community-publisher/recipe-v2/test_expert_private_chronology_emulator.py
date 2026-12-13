"""Retirement phase ordering in the genuine #159 demo, with no observed writes."""
from dataclasses import replace
import unittest

from account_erasure import Phase, Progress
from expert_private_chronology_demo import observe_private_boundary
from expert_retirement_receipt import TrustedPreflight
from expert_retirement_seal_demo import SEAL_COLLECTION
import test_expert_retirement_seal_emulator as fixture


@unittest.skipUnless(not getattr(fixture.RetirementSealTests, "__unittest_skip__", False),
                     "exact #159 demo required")
class PrivateEvidenceOrderTests(unittest.TestCase):
    setUp = fixture.RetirementSealTests.setUp
    seed = fixture.RetirementSealTests.seed
    put = fixture.RetirementSealTests.put
    claim = fixture.RetirementSealTests.claim
    run_plan = fixture.RetirementSealTests.run_plan
    setup_receipt = fixture.RetirementSealTests.setup_receipt
    pin = fixture.RetirementSealTests.pin
    plan_and_pin = fixture.RetirementSealTests.plan_and_pin
    run_retire = fixture.RetirementSealTests.run_retire
    seal = fixture.RetirementSealTests.seal
    read_scope = fixture.RetirementSealTests.read_scope

    def check(self, *, generation=None, expected=None):
        request = self.db.request
        transactions = set()
        def read_only(method, suffix, body=None):
            self.assertIn(suffix, {":beginTransaction", ":batchGet", ":runQuery", ":rollback"})
            if suffix == ":beginTransaction":
                self.assertEqual(body, {"options": {"readOnly": {}}})
            if suffix == ":batchGet":
                transactions.add(body["transaction"])
            return request(method, suffix, body)
        self.db.request = read_only
        try:
            result = observe_private_boundary(
                self.db, self.operations, self.lease, original_generation=generation or self.original,
                preflight=expected or self.preflight)
        finally:
            self.db.request = request
        self.assertLessEqual(len(transactions), 1)
        return result

    def test_pending_requires_preservation_and_verify_is_not_private_eligibility(self):
        before = self.run_plan()
        self.preflight = TrustedPreflight(before.digest, before.successor_digest, before.attribution_digest)
        self.assertEqual(self.check().status, "preserve_sources_until_public_evidence_sealed")
        self.plan_and_pin()
        self.assertEqual(self.run_retire(), "synthetic_retirement_committed")
        self.assertEqual(self.seal(), "synthetic_retirement_sealed")
        self.assertTrue(self.operations.save(self.lease, Progress(phase=Phase.VERIFY)))
        self.lease = self.claim()
        self.assertEqual(self.check().status, "unsupported_progress")

    def test_public_requires_actual_durable_seal_and_keeps_private_data(self):
        self.plan_and_pin()
        self.assertEqual(self.check().status, "retirement_unproven")
        self.assertEqual(self.run_retire(), "synthetic_retirement_committed")
        self.assertEqual(self.check().status, "public_seal_required")
        self.assertEqual(self.seal(), "synthetic_retirement_sealed")
        before = self.read_scope()
        result = self.check()
        self.assertEqual(result.status, "eligible_for_private_rehearsal_only")
        self.assertIn("private_job_and_review_evidence_still_retained", result.limitations)
        self.assertIn("retirement_receipt_still_retained", result.limitations)
        self.assertEqual(self.read_scope(), before)

    def test_generation_digest_source_and_seal_mismatches_reject(self):
        self.plan_and_pin()
        self.assertEqual(self.run_retire(), "synthetic_retirement_committed")
        self.assertEqual(self.seal(), "synthetic_retirement_sealed")
        self.assertEqual(self.check(generation=self.original + 1).status, "generation_mismatch")
        self.assertEqual(self.check(expected=replace(self.preflight, ancestry="9" * 64)).status,
                         "invalid_retirement_receipt")
        self.put((SEAL_COLLECTION, self.key), {"schema": 2, "generation": self.original})
        self.assertEqual(self.check().status, "public_seal_mismatch")
        self.put(("expertV2PrivateReviews", self.job), {"ownerUid": self.uid})
        self.assertEqual(self.check().status, "attribution_changed")
