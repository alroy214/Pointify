"""Disposable three-lane integration; all writes are fixture setup."""
import unittest

from account_erasure import LEASE_SECONDS, Phase, Progress, Rejected
from firestore_server import Timestamp
from joined_erasure_verify_demo import observe_joined
import test_expert_retirement_seal_emulator as fixture


@unittest.skipUnless(not getattr(fixture.RetirementSealTests, "__unittest_skip__", False),
                     "exact #159, #160 and #179 demo dependencies required")
class JoinedVerifyTests(unittest.TestCase):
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

    def ready(self):
        self.plan_and_pin()
        self.assertEqual(self.run_retire(), "synthetic_retirement_committed")
        self.assertEqual(self.seal(), "synthetic_retirement_sealed")
        self.assertTrue(self.operations.save(self.lease, Progress(phase=Phase.VERIFY)))
        self.lease = self.claim()
        self.other = "neighbor_vector_fixture"
        self.other_vector = ("designs", self.other + "_1")
        self.other_backup = ("pointifyPrivateBackups", self.other, "snapshots", "current")
        self.put(self.other_vector, {"ownerUid": self.other, "slot": "1", "status": "published", "rating": 0})
        self.put(self.other_backup, self.backup())

    def backup(self):
        return {"schema": 1, "revision": 1, "updatedAt": Timestamp("2026-12-13T00:00:00Z"),
                "payload": b"synthetic only"}

    def inspect(self, generation=None, proof=lambda _: True):
        request = self.db.request
        def guarded(method, suffix, body=None):
            self.assertNotEqual(suffix, ":commit")
            if suffix == ":beginTransaction":
                self.assertEqual(body, {"options": {"readOnly": {}}})
            if body and "documents" in body:
                self.assertNotIn(self.db.path(self.other_backup), body["documents"])
            return request(method, suffix, body)
        self.db.request = guarded
        try:
            return observe_joined(self.db, self.operations, self.lease,
                                  original_generation=generation or self.original,
                                  preflight=self.preflight, demo_quiesced=proof)
        finally:
            self.db.request = request

    def neighbors(self):
        return self.db.transact(lambda tx: (self.db.read(
            tx, self.other_vector, self.other_backup, ("expertV2PublicMedia", self.b)), []), read_only=True)

    def test_known_scope_clear_is_not_erasure_and_neighbors_unchanged(self):
        self.ready()
        before = self.neighbors()
        result = self.inspect()
        self.assertTrue(result.known_public_vector_backup_clear, result)
        self.assertIn("expert_private_source_retained", result.findings)
        self.assertIn("expert_retirement_receipt_retained_by_contract", result.findings)
        self.assertIn("auth_not_verified_or_removed", result.limitations)
        self.assertEqual(before, self.neighbors())

    def test_one_residual_each_lane_and_unknown_public_provenance(self):
        self.ready()
        self.put(("profiles", self.uid), {"handle": "lunar_fox_1234", "displayName": "lunar_fox_1234"})
        self.put(("handles", "lunar_fox_1234"), {"uid": self.uid})
        self.put(("pointifyPrivateBackups", self.uid, "snapshots", "current"), self.backup())
        self.put(("expertV2PublicationCounts", self.owner), {"active": 1})
        self.seed("unresolved_public_fixture", job=False)
        result = self.inspect()
        self.assertFalse(result.known_public_vector_backup_clear, result)
        self.assertTrue({"vector_profile_present", "backup_current_snapshot_present",
                         "expert_public_count_present", "expert_public_attribution_unknown"} <= set(result.findings),
                        result)

    def test_generation_or_quiescence_lost_between_lanes_rejects(self):
        self.ready()
        with self.assertRaises(Rejected):
            self.inspect(generation=self.original + 1)
        calls = iter([True, True, True, True, False])
        with self.assertRaises(Rejected):
            self.inspect(proof=lambda _: next(calls, False))
        self.now += LEASE_SECONDS
        with self.assertRaises(Rejected):
            self.inspect()
