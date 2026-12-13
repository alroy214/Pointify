from hashlib import sha256
from unittest.mock import patch
import unittest

from durable_visibility_proof_demo import COLLECTION
from preview_native_visibility_function import LIVE_RECEIPTS, _QUOTA
from preview_visibility_spark_policy import SparkProofLimits, SparkVisibilityProofPolicy
from test_preview_native_visibility_function import NativeVisibilityFunctionTest


class SparkFixture(NativeVisibilityFunctionTest):
    def setUp(self):
        super().setUp()
        self.limits = SparkProofLimits(window_seconds=60, per_owner_mints=2, global_mints=3,
                                      cleanup_batch=2, cleanup_grace_seconds=10)
        self.policy = SparkVisibilityProofPolicy(self.db, enabled=True, demo=True, limits=self.limits)

    def test_admission_through_real_handler_mints_only_with_both_budgets(self):
        limited = self.build(admit_proof=self.policy.admit)
        disabled = self.build(admit_proof=SparkVisibilityProofPolicy(self.db).admit)
        with self.assertRaises(PermissionError):
            disabled.challenge(bearer="owner-token", action="hide", revision="0")
        proof = self.ticket(service=limited)
        self.assertEqual(self.call(proof=proof, payload={"hidden":True,"expectedRevision":"0"}, service=limited),
                         (200, {"hidden": True, "revision":"1"}))
        with self.assertRaises(PermissionError):
            self.ticket(action="restore", revision="1", service=limited)
        limited.challenge(bearer="other-token", action="hide", revision="0")
        with self.assertRaises(PermissionError):
            limited.challenge(bearer="other-token", action="hide", revision="0")
        owner = sha256(b"synthetic_owner").hexdigest()
        other = sha256(b"synthetic_neighbor").hexdigest()
        self.assertEqual(self.get((_QUOTA, owner)).fields["count"], 2)
        self.assertEqual(self.get((_QUOTA, other)).fields["count"], 1)
        self.assertEqual(self.get((_QUOTA, "global")).fields["count"], 3)
        self.now += self.limits.window_seconds
        limited.challenge(bearer="owner-token", action="restore", revision="1")
        self.assertEqual(self.get((_QUOTA, owner)).fields["count"], 1)
        self.assertEqual(self.get((_QUOTA, "global")).fields["count"], 1)

    def add_receipt(self, collection, identifier, expiry):
        self.put((collection, identifier), owner="a"*64, session="b"*64, action="hide", revision="0", expiresAt=expiry)

    def test_cleanup_bound_and_does_not_touch_active_grace_or_old_collection(self):
        for digit in "123":
            self.add_receipt(LIVE_RECEIPTS, digit*64, self.now-20)
        self.add_receipt(LIVE_RECEIPTS, "4"*64, self.now-10)  # At grace cutoff: retained.
        self.add_receipt(LIVE_RECEIPTS, "5"*64, self.now+20)
        self.add_receipt(COLLECTION, "6"*64, self.now-30)
        self.put(("designs","neighbor"), status="published")
        request = self.db.request
        commits = []
        def spy(method, suffix, body=None):
            result = request(method, suffix, body)
            if suffix == ":commit":
                commits.append(body["writes"])
            return result
        with patch.object(self.db, "request", side_effect=spy):
            self.assertEqual(self.policy.cleanup_expired(clock=lambda:self.now), 2)
            self.assertEqual(self.policy.cleanup_expired(clock=lambda:self.now), 1)
            self.assertEqual(self.policy.cleanup_expired(clock=lambda:self.now), 0)
        self.assertEqual([len(x) for x in commits], [2,1])
        for batch in commits:
            self.assertTrue(all(set(w) == {"delete","currentDocument"} and
                                f"/{LIVE_RECEIPTS}/" in w["delete"] and w["currentDocument"]["updateTime"]
                                for w in batch))
        for path in ((LIVE_RECEIPTS,"4"*64),(LIVE_RECEIPTS,"5"*64),(COLLECTION,"6"*64),("designs","neighbor")):
            self.assertIsNotNone(self.get(path))

    def test_malformed_expired_receipt_fails_closed(self):
        path = (LIVE_RECEIPTS, "a"*64)
        self.put(path, expiresAt=self.now-20, unrelated=True)
        with self.assertRaises(PermissionError):
            self.policy.cleanup_expired(clock=lambda:self.now)
        self.assertIsNotNone(self.get(path))


if __name__ == "__main__":
    suite = unittest.TestSuite(SparkFixture(name) for name in (
        "test_admission_through_real_handler_mints_only_with_both_budgets",
        "test_cleanup_bound_and_does_not_touch_active_grace_or_old_collection",
        "test_malformed_expired_receipt_fails_closed",
    ))
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    if not result.wasSuccessful() or result.skipped or result.testsRun != 3:
        raise SystemExit(1)
