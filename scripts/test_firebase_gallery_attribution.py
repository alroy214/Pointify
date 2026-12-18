from hashlib import sha256
from types import SimpleNamespace
import unittest

from firebase_gallery_attribution import resolve_expert_owner, Unavailable
from firestore_server import fields

UID = "owner-demo"
OWNER_KEY = sha256(UID.encode()).hexdigest()
JOB = OWNER_KEY + "-demo"
PUB = sha256(JOB.encode()).hexdigest()


class Fake:
    read_count = 0
    uid = UID

    def __init__(self):
        self.rows = [{"document": {"name": self.path(("expertV2TrustedJobs", JOB)),
                                   "fields": fields({"status": "published", "owner": OWNER_KEY,
                                                     "publicationId": PUB})}}]

    def path(self, parts):
        return "projects/demo/databases/(default)/documents/" + "/".join(parts)

    def request(self, method, path, body):
        assert method == "POST" and path == ":runQuery" and body["transaction"] == "same-tx"
        assert body["structuredQuery"]["limit"] == 2
        return self.rows

    def read(self, tx, path, mask):
        assert tx == "same-tx" and path == ("expertV2PrivateReviews", JOB) and mask == ["ownerUid"]
        self.read_count += 1
        return [SimpleNamespace(fields={"ownerUid": self.uid})]


class AttributionTest(unittest.TestCase):
    def test_exact_join(self):
        self.assertEqual(resolve_expert_owner(Fake(), "same-tx", PUB, OWNER_KEY), UID)

    def test_foreign_review_fails_closed(self):
        fake = Fake()
        fake.uid = "different-owner"
        self.assertIsNone(resolve_expert_owner(fake, "same-tx", PUB, OWNER_KEY))

    def test_wrong_path_never_reads_review(self):
        fake = Fake()
        fake.rows[0]["document"]["name"] = "other-project/documents/expertV2TrustedJobs/" + JOB
        self.assertIsNone(resolve_expert_owner(fake, "same-tx", PUB, OWNER_KEY))
        self.assertEqual(fake.read_count, 0)

    def test_duplicate_join_aborts_snapshot(self):
        fake = Fake()
        fake.rows *= 2
        with self.assertRaises(Unavailable):
            resolve_expert_owner(fake, "same-tx", PUB, OWNER_KEY)

    def test_unattributed_legacy_has_no_owner(self):
        fake = Fake()
        fake.rows = [{"readTime": "2026-12-18T00:00:00Z"}]
        self.assertIsNone(resolve_expert_owner(fake, "same-tx", PUB, OWNER_KEY))
        self.assertEqual(fake.read_count, 0)
