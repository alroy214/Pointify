"""Seal fixture tests: no real data or writes outside the demo project."""
import unittest

from expert_atomic_retirement_demo import PIN_COLLECTION
from expert_retirement_seal_demo import SEAL_COLLECTION, seal_fixture
import test_expert_atomic_retirement_emulator as fixture


@unittest.skipUnless(not getattr(fixture.AtomicRetirementTests, "__unittest_skip__", False),
                     "exact #159 demo required")
class RetirementSealTests(unittest.TestCase):
    setUp = fixture.AtomicRetirementTests.setUp
    seed = fixture.AtomicRetirementTests.seed
    put = fixture.AtomicRetirementTests.put
    claim = fixture.AtomicRetirementTests.claim
    run_plan = fixture.AtomicRetirementTests.run_plan
    setup_receipt = fixture.AtomicRetirementTests.setup_receipt
    pin = fixture.AtomicRetirementTests.pin
    plan_and_pin = fixture.AtomicRetirementTests.plan_and_pin
    run_retire = fixture.AtomicRetirementTests.run_retire
    read_scope = fixture.AtomicRetirementTests.read_scope

    def read_seal(self):
        return self.db.transact(lambda tx: (self.db.read(
            tx, (SEAL_COLLECTION, self.key)), []), read_only=True)[0]

    def seal(self, generation=None):
        return seal_fixture(self.db, self.operations, self.lease,
                            generation=generation or self.original, preflight=self.preflight)

    def test_exact_seal_is_only_write_and_new_current_lease_can_replay(self):
        self.plan_and_pin()
        self.assertEqual(self.run_retire(), "synthetic_retirement_committed")
        before = self.read_scope()
        self.assertEqual(self.seal(), "synthetic_retirement_sealed")
        record = self.read_seal()
        self.assertEqual(record.fields["receiptVersion"], before[6].version)
        self.assertEqual(before, self.read_scope())
        self.assertEqual(self.seal(), "seal_already_recorded")
        self.assertEqual(self.read_seal(), record)
        self.now += fixture.fixture.fixture.LEASE_SECONDS
        self.assertEqual(self.seal(), "lease_rejected")
        self.lease = self.claim()
        self.assertEqual(self.seal(), "seal_already_recorded")
        self.assertEqual(self.read_seal(), record)

    def test_no_seal_before_real_receipt_or_without_independent_pin(self):
        self.plan_and_pin()
        self.assertEqual(self.seal(), "retirement_unproven")
        self.assertIsNone(self.read_seal())
        self.assertEqual(self.run_retire(), "synthetic_retirement_committed")
        self.put((PIN_COLLECTION, self.key), {"writer": "wrong"})
        self.assertEqual(self.seal(), "independent_fixture_pin_missing_or_changed")
        self.assertIsNone(self.read_seal())
        self.assertEqual(self.seal(self.original + 1), "generation_mismatch")
        self.assertIsNone(self.read_seal())

    def test_review_version_drift_and_conflicting_seal_fail_closed(self):
        self.plan_and_pin()
        self.assertEqual(self.run_retire(), "synthetic_retirement_committed")
        self.put((SEAL_COLLECTION, self.key), {"schema": 1, "generation": self.original})
        conflict = self.read_seal()
        self.assertEqual(self.seal(), "seal_conflict")
        self.assertEqual(self.read_seal(), conflict)
        self.put(("expertV2PrivateReviews", self.job), {"ownerUid": self.uid})
        self.assertEqual(self.seal(), "attribution_changed")
        self.assertEqual(self.read_seal(), conflict)
