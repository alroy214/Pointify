from datetime import datetime, timezone
import unittest

from firebase_spark_expert_erasure import ExpertPublication
from firebase_spark_owner_manifest import ReviewedExpert, build_owner_manifest

class SparkOwnerManifestTest(unittest.TestCase):
    time = datetime(2026, 12, 14, tzinfo=timezone.utc)
    uid = "fixture_owner"
    manifest = "a" * 64
    hash = "b" * 64

    def build(self, rows):
        return build_owner_manifest(self.uid, self.manifest, rows, now=self.time)

    def row(self, i, *, proof_uid=None, proof_hash=None):
        pid = f"{i:064x}"
        return ReviewedExpert(ExpertPublication(pid, self.uid, self.hash,
              "2026-12-14T15:00:00.123456Z", i == 0),
              pid, proof_uid or self.uid, proof_hash or self.hash)

    def test_only_reviewed_data_in_bounded_current_pages(self):
        result = self.build(self.row(i) for i in reversed(range(21)))
        root = f"accountErasureExpertManifests/{self.uid}"
        self.assertEqual(result[root]["pageCount"], 2)
        self.assertEqual(result[root]["publicationCount"], 21)
        first = result[f"{root}/pages/{self.manifest}_000"]["publications"]
        self.assertEqual(len(first), 20)
        self.assertEqual(set(first[0]), {"publicationId","mediaSha256","mediaUpdateTime","inRecentFeed"})
        self.assertTrue(first[0]["inRecentFeed"])
        self.assertEqual(len(result[f"{root}/pages/{self.manifest}_001"]["publications"]), 1)

    def test_mixed_owner_hash_duplicates_or_oversize_get_no_manifest(self):
        for invalid in (
            [self.row(1, proof_uid="neighbor")],
            [self.row(1, proof_hash="c"*64)],
            [self.row(1),self.row(1)],
            (self.row(i) for i in range(201)),
        ):
            with self.assertRaises(ValueError):
                self.build(invalid)
