"""Only disposable fixture projects and typed benign test examples."""
import unittest

from expert_atomic_retirement_demo import PIN_COLLECTION, retire_fixture
from expert_retirement_receipt import COLLECTION
import test_expert_retirement_receipt_emulator as fixture


@unittest.skipUnless(not getattr(fixture.RetirementReceiptTests, "__unittest_skip__", False),
                     "exact #159 demo required")
class AtomicRetirementTests(unittest.TestCase):
    setUp = fixture.RetirementReceiptTests.setUp
    seed = fixture.RetirementReceiptTests.seed
    put = fixture.RetirementReceiptTests.put
    claim = fixture.RetirementReceiptTests.claim
    run_plan = fixture.RetirementReceiptTests.run_plan
    verify = fixture.RetirementReceiptTests.verify
    setup_receipt = fixture.RetirementReceiptTests.setup_receipt

    def pin(self, **overrides):
        r = self.preflight
        self.put((PIN_COLLECTION, self.key), dict(
            writer="exclusive-synthetic-writer-v1", generation=self.original, operation=self.key,
            snapshot=r.snapshot, successor=r.successor, ancestry=r.ancestry) | overrides)

    def plan_and_pin(self):
        self.setup_receipt()
        self.pin()

    def run_retire(self):
        return retire_fixture(self.db, self.operations, self.lease, generation=self.original)

    def read_scope(self):
        return self.db.transact(lambda tx: (self.db.read(
            tx, ("expertV2PublicMedia", self.a), ("expertV2PublicationCounts", self.owner),
            ("expertV2PublicFeed", "recent"), ("expertV2PublicMedia", self.b),
            ("expertV2TrustedJobs", self.job), ("expertV2PrivateReviews", self.job),
            (COLLECTION, self.key)), []), read_only=True)

    def test_exact_atomic_commit_and_independent_observer(self):
        self.put(("expertV2PublicFeed", "recent"), {"ids": [self.b, self.a], "unrelatedField": 7})
        self.plan_and_pin()
        before = self.read_scope()
        commits = []
        request = self.db.request
        def collect(method, suffix, body=None):
            if suffix == ":commit":
                commits.append(body)
            return request(method, suffix, body)
        self.db.request = collect
        try:
            self.assertEqual(self.run_retire(), "synthetic_retirement_committed")
        finally:
            self.db.request = request
        self.assertEqual(len(commits), 1)
        self.assertEqual(len(commits[0]["writes"]), 4)
        after = self.read_scope()
        self.assertEqual(after[:2], [None, None])
        self.assertEqual(after[2].fields, {"ids": [self.b], "unrelatedField": 7})
        self.assertEqual(after[3:6], before[3:6])
        self.assertIsNotNone(after[6])
        self.assertEqual(self.verify(), "typed_retirement_evidence")

    def test_missing_writer_pin_and_invalid_ancestry_write_nothing(self):
        self.setup_receipt()
        before = self.read_scope()
        self.assertEqual(self.run_retire(), "missing_fixture_writer_evidence")
        self.assertEqual(self.read_scope(), before)
        self.pin(writer="wrong-fixture")
        self.assertEqual(self.run_retire(), "missing_fixture_writer_evidence")
        self.assertEqual(self.read_scope(), before)
        self.pin(ancestry="b" * 64)
        self.assertEqual(self.run_retire(), "stale_fixture_preflight")
        self.assertEqual(self.read_scope(), before)

    def test_stale_feed_or_expired_lease_does_not_write(self):
        self.plan_and_pin()
        self.put(("expertV2PublicFeed", "recent"), {"ids": [self.a, self.b]})
        before = self.read_scope()
        self.assertEqual(self.run_retire(), "stale_fixture_preflight")
        self.assertEqual(self.read_scope(), before)
        self.now += fixture.fixture.LEASE_SECONDS
        self.assertEqual(self.run_retire(), "lease_rejected")
        self.assertEqual(self.read_scope(), before)

    def test_rejected_commit_has_no_partial_persistence(self):
        self.plan_and_pin()
        before = self.read_scope()
        request = self.db.request
        attempted = []
        def stale_at_commit(method, suffix, body=None):
            if suffix == ":commit":
                attempted.append(suffix)
                body["writes"][0]["currentDocument"]["updateTime"] = "2026-01-01T00:00:00Z"
            return request(method, suffix, body)
        self.db.request = stale_at_commit
        try:
            self.assertEqual(self.run_retire(), "unavailable_inventory")
        finally:
            self.db.request = request
        self.assertEqual(attempted, [":commit"])
        self.assertEqual(self.read_scope(), before)
