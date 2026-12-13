"""Only exact synthetic sealed records in the real local emulator."""
import os
import unittest

from account_erasure import LEASE_SECONDS
from expert_private_removal_demo import CLEANUP, remove_sealed_private_pair
from expert_retirement_receipt import COLLECTION
from expert_retirement_seal_demo import SEAL_COLLECTION
from expert_retirement_sequence_demo import _ELIGIBLE
import test_expert_retirement_sequence_emulator as fixture


@unittest.skipUnless(os.getenv("FIRESTORE_EMULATOR_HOST"), "isolated fixture only")
class PrivateRemovalTests(unittest.TestCase):
    setUp = fixture.SequenceTests.setUp
    put = fixture.SequenceTests.put
    seed = fixture.SequenceTests.seed
    claim = fixture.SequenceTests.claim
    get = fixture.SequenceTests.get
    component = fixture.SequenceTests.component
    public_lease = fixture.SequenceTests.public_lease

    def public(self):
        pending = self.claim()
        self.assertEqual(self.component().preserve_pending(pending), "pending_attribution_checkpointed")
        return self.public_lease(pending)

    def eligible(self):
        lease = self.public()
        for state in ("synthetic_retirement_committed", "synthetic_retirement_sealed",
                      "private_rehearsal_eligibility_recorded"):
            self.assertEqual(self.component().advance_public(lease), state)
        return lease

    def test_actual_two_exact_removals_and_durable_replay_preserve_neighbor_and_ancestry(self):
        lease = self.eligible()
        _, _, neighbor = self.seed("unrelated_fixture", public=False)
        paths = (("expertV2TrustedJobs", neighbor), ("expertV2PrivateReviews", neighbor),
                 (COLLECTION, self.key), (SEAL_COLLECTION, self.key), (_ELIGIBLE, self.key),
                 ("expertRecipeRequests", self.uid, "slots", "1"))
        before = self.get(*paths)
        original = self.get(self.job, self.review)
        commits = []
        request = self.db.request
        def capture(method, suffix, body=None):
            if suffix == ":commit":
                commits.append(body)
            return request(method, suffix, body)
        self.db.request = capture
        try:
            self.assertEqual(remove_sealed_private_pair(self.component(), lease), "synthetic_private_pair_retired")
        finally:
            self.db.request = request
        self.assertEqual(len(commits), 1)
        self.assertEqual(commits[0]["writes"][:2], [
            {"delete": self.db.path(path), "currentDocument": {"updateTime": row.version}}
            for path, row in zip((self.job, self.review), original, strict=True)
        ])
        self.assertEqual(self.get(self.job, self.review), [None, None])
        checkpoint, = self.get((CLEANUP, self.key))
        self.now += LEASE_SECONDS
        self.assertEqual(remove_sealed_private_pair(self.component(), self.claim()), "private_pair_already_retired")
        self.assertEqual(self.get((CLEANUP, self.key))[0], checkpoint)
        self.assertEqual(self.get(*paths), before)
        self.assertEqual(self.fake_auth, {self.uid: self.gen})

    def test_missing_milestone_or_changed_source_cannot_delete_evidence(self):
        lease = self.public()
        self.assertEqual(remove_sealed_private_pair(self.component(), lease), "public_retirement_not_sealed")
        for state in ("synthetic_retirement_committed", "synthetic_retirement_sealed"):
            self.assertEqual(self.component().advance_public(lease), state)
        before = self.get(self.job, self.review)
        self.assertEqual(remove_sealed_private_pair(self.component(), lease), "private_pair_unverified")
        self.assertEqual(self.get(self.job, self.review), before)
        self.assertEqual(self.component().advance_public(lease), "private_rehearsal_eligibility_recorded")
        self.put(self.review, before[1].fields | {"fixtureRevision": 4})
        updated = self.get(self.job, self.review)
        self.assertEqual(remove_sealed_private_pair(self.component(), lease), "private_pair_unverified")
        self.assertEqual(self.get(self.job, self.review), updated)
        self.assertIsNone(self.get((CLEANUP, self.key))[0])

    def test_unexpected_descendant_blocks(self):
        lease = self.eligible()
        self.put((*self.review, "unexpectedLegacy", "fixture"), {"data": True})
        before = self.get(self.job, self.review)
        self.assertEqual(remove_sealed_private_pair(self.component(), lease), "private_pair_unverified")
        self.assertEqual(self.get(self.job, self.review), before)
        self.assertIsNone(self.get((CLEANUP, self.key))[0])
