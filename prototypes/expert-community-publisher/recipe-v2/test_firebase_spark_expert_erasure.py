"""Offline contract checks. No Firebase SDK, credentials or network."""
import unittest

from firebase_spark_expert_erasure import (
    ExpertPublication,
    ReviewRequired,
    erase_expert_publications,
)

class SparkExpertErasureTest(unittest.TestCase):
    def setUp(self):
        self.uid = "fixture_uid"
        self.stamp = "2026-12-14T15:00:00.123456Z"
        self.listed = ExpertPublication("a"*64, self.uid, "b"*64, self.stamp, True)
        self.unlisted = ExpertPublication("c"*64, self.uid, "d"*64, self.stamp, False)
        self.state = {}
        self.writes = []

    def checkpoint(self, entry, desired):
        prior = self.state.get(entry)
        if (prior, desired) in ((None, "pending"), ("pending", "acknowledged")):
            self.state[entry] = desired
        return prior

    def commit(self, body):
        self.writes.append(body["writes"])
        return {"commitTime": self.stamp, "writeResults": [{} for _ in body["writes"]]}

    def erase(self, entries, commit=None):
        return erase_expert_publications(entries, authenticated_uid=self.uid,
                                         commit=commit or self.commit, checkpoint=self.checkpoint)

    def test_exact_non_blind_commit_shapes_and_resume(self):
        expected = (self.listed.publication_id, self.unlisted.publication_id)
        self.assertEqual(self.erase([self.listed, self.unlisted]), expected)
        self.assertEqual(self.erase([self.listed, self.unlisted]), expected)
        self.assertEqual([len(batch) for batch in self.writes], [2, 1])
        transform = self.writes[0][0]["transform"]["fieldTransforms"][0]
        self.assertEqual(transform, {"fieldPath": "ids", "removeAllFromArray":
                                    {"values": [{"stringValue": self.listed.publication_id}]}})
        self.assertEqual(self.writes[0][1]["currentDocument"], {"updateTime": self.stamp})
        self.assertTrue(self.writes[1][0]["delete"].endswith("/" + self.unlisted.publication_id))

    def test_mixed_scope_and_duplicates_fail_before_writes(self):
        neighbor = ExpertPublication("e"*64, "neighbor", "b"*64, self.stamp, True)
        for invalid in ([self.listed, neighbor], [self.listed, self.listed]):
            with self.assertRaises(ValueError):
                self.erase(invalid)
        self.assertEqual(self.writes, [])

    def test_missing_or_invalid_acknowledgement_is_not_a_success(self):
        for failed in (lambda _: {}, lambda _: None):
            self.state.clear()
            with self.assertRaises(ReviewRequired):
                self.erase([self.listed], failed)
            with self.assertRaises(ReviewRequired):
                self.erase([self.listed])
        self.assertEqual(self.writes, [])
