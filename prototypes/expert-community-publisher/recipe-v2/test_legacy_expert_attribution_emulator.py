"""Real demo REST tests. The inventory itself has no Firestore write path."""
from hashlib import sha256
import json
import os
import unittest

from firestore_server import Firestore, Timestamp
from legacy_expert_attribution import DEMO_PROJECT, InventoryUnavailable, inventory_page

STAMP = "2026-12-12T12:43:45.123Z"
PNG_HASH = sha256(b"hashed fixture only").hexdigest()
RECIPE = dict(version=2, model=1, seed=24, format=0, motion=0, hotX=9, hotY=9,
              tokenIds=[21, 31, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0])


def recipe_digest(recipe):
    return sha256(json.dumps(recipe, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


@unittest.skipUnless(os.environ.get("FIRESTORE_EMULATOR_HOST"), "requires disposable demo Firestore")
class AttributionEmulatorTest(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(DEMO_PROJECT, emulator=True)
        # Each case has only its own fixture inventory, no cross-case leftovers.
        from urllib.request import Request, urlopen
        host = os.environ["FIRESTORE_EMULATOR_HOST"]
        with urlopen(Request(f"http://{host}/emulator/v1/projects/{DEMO_PROJECT}/databases/(default)/documents",
                             method="DELETE"), timeout=5):
            pass

    def put(self, path, row):
        self.db.request("POST", ":commit", {"writes": [self.db.write(path, row)]})

    def remove(self, path):
        self.db.request("POST", ":commit", {"writes": [{"delete": self.db.path(path)}]})

    def seed(self, uid="fixture_a", *, slot=1, public=True, job=True, review=True, recipe=True,
             public_overrides=None, job_overrides=None, review_overrides=None, recipe_overrides=None):
        owner = sha256(uid.encode()).hexdigest()
        job_id = sha256(f"{slot}:{STAMP}".encode()).hexdigest()
        identifier = f"{owner}-{job_id}"
        publication = sha256(identifier.encode()).hexdigest()
        meta = dict(sha256=PNG_HASH, mime="image/png", hotspotX=.25, hotspotY=.5)
        if public:
            self.put(("expertV2PublicMedia", publication),
                     meta | {"status": "published"} | (public_overrides or {}))
        if job:
            self.put(("expertV2TrustedJobs", identifier), {
                "owner": owner, "status": "published", "publicationId": publication,
                "digest": recipe_digest(RECIPE), "reviewSha256": PNG_HASH,
                "provider": "primary", "generation": 1,
            } | (job_overrides or {}))
        if review:
            self.put(("expertV2PrivateReviews", identifier),
                     meta | {"ownerUid": uid, "createdAt": Timestamp(STAMP), "payload": b"not read"}
                     | (review_overrides or {}))
        if recipe:
            self.put(("expertRecipeRequests", uid, "slots", str(slot)), {
                "ownerUid": uid, "createdAt": Timestamp(STAMP), "recipe": RECIPE | (recipe_overrides or {}),
            })
        return publication, owner, identifier

    def inventory(self, **kwargs):
        request = self.db.request
        reads = []
        def guarded(method, suffix, body=None):
            if suffix == ":beginTransaction":
                assert body == {"options": {"readOnly": {}}}
            if suffix == ":batchGet":
                project = body["mask"]["fieldPaths"]
                assert "payload" not in project
                assert len(body["documents"]) <= 10
                reads.append(suffix)
            if suffix == ":runQuery":
                query = body["structuredQuery"]
                assert "transaction" in body
                assert query["limit"] <= 11
                assert all(field["fieldPath"] != "payload" for field in query["select"]["fields"])
                reads.append(suffix)
            assert suffix != ":commit"
            return request(method, suffix, body)
        self.db.request = guarded
        try:
            result = inventory_page(self.db, **kwargs)
        finally:
            self.db.request = request
        assert reads
        return result

    def test_unique_trusted_matches_and_unrelated_owner_paginate_without_guessing(self):
        a, a_owner, _ = self.seed("fixture_a")
        b_owner = sha256(b"fixture_b").hexdigest()
        b, _, _ = self.seed("fixture_b", public_overrides={"ownerKey": b_owner})
        # Input and public recent-feed order do not select owner or inventory order.
        self.put(("expertV2PublicFeed", "recent"), {"ids": [b]})
        first = self.inventory(limit=1)
        second = self.inventory(after=first.next_cursor, limit=1)
        self.assertEqual(first.next_cursor, min(a, b))
        self.assertIsNone(second.next_cursor)
        result = {x.publication_id: x for page in (first, second) for x in page.results}
        self.assertEqual((result[a].status, result[a].owner_key), ("legacy_owner_verified", a_owner))
        self.assertEqual((result[b].status, result[b].owner_key), ("existing_owner_verified", b_owner))

    def test_conflicting_trusted_reverse_links_remain_unresolved(self):
        pub, _, _ = self.seed()
        _, _, competing = self.seed("fixture_b", public=False, job_overrides={"publicationId": pub})
        item, = self.inventory().results
        self.assertEqual((item.status, item.owner_key), ("ambiguous_trusted_jobs", None))
        self.remove(("expertV2TrustedJobs", competing))
        self.assertEqual(self.inventory().results[0].status, "legacy_owner_verified")

    def test_invalid_deterministic_id_and_unrelated_private_review_owner(self):
        pub, _, key = self.seed(review_overrides={"ownerUid": "unrelated-synthetic-owner"})
        item, = self.inventory().results
        self.assertEqual((item.status, item.owner_key), ("review_owner_mismatch", None))
        self.remove(("expertV2TrustedJobs", key))
        self.seed("unrelated-synthetic-owner", public=False, job_overrides={"publicationId": pub})
        item, = self.inventory().results
        self.assertEqual((item.status, item.owner_key), ("invalid_trusted_job", None))

    def test_mismatched_stored_preview_digest_and_original_recipe(self):
        self.seed(job_overrides={"reviewSha256": "a" * 64})
        self.assertEqual(self.inventory().results[0].status, "render_metadata_mismatch")
        self.seed(recipe_overrides={"seed": 987})
        item, = self.inventory().results
        self.assertEqual((item.status, item.owner_key), ("recipe_mismatch", None))

    def test_missing_trust_records_and_evicted_recipe_never_infer_owner(self):
        self.seed(job=False)
        self.assertEqual(self.inventory().results[0].status, "missing_trusted_job")
        _, _, identifier = self.seed()
        self.remove(("expertV2PrivateReviews", identifier))
        self.assertEqual(self.inventory().results[0].status, "missing_private_review")
        self.seed()
        self.remove(("expertRecipeRequests", "fixture_a", "slots", "1"))
        item, = self.inventory().results
        self.assertEqual((item.status, item.owner_key), ("original_recipe_unavailable", None))

    def test_no_legacy_public_row_and_input_bounds(self):
        self.seed(public=False)
        self.assertEqual(self.inventory().results, ())
        for kwargs in ({"after": "not-a-document-id"}, {"limit": 11}, {"limit": True}):
            with self.subTest(kwargs=kwargs), self.assertRaises(InventoryUnavailable):
                inventory_page(self.db, **kwargs)


if __name__ == "__main__":
    unittest.main()
