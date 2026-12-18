import unittest

from firebase_gallery_catalog import Unavailable
from firebase_gallery_sources import PREFIX, read_verified_sources
from firebase_gallery_projection import plan
from firestore_server import Timestamp, fields

TIME = "2026-12-18T00:00:00Z"
POINTER = {"shape": "Arrow", "fill": -1, "outline": -2, "size": 32,
           "stroke": 1.0, "opacity": 1.0, "x": 0.3, "y": 0.4}
ROW = fields({"status": "published", "publishedAt": Timestamp(TIME), "ownerUid": "maya",
              "pointer": POINTER, "hasImage": False, "version": 1})


class Fake:
    prefix = PREFIX
    omit = False
    pending = False
    explicit_owner_visibility = False

    def path(self, parts):
        return PREFIX + "/" + "/".join(parts)

    def request(self, method, route, body):
        assert method == "POST" and body["transaction"] == "exact-transaction"
        if route == ":runQuery":
            query = body["structuredQuery"]
            if query["from"][0]["collectionId"] == "designs":
                return [{"document": {"name": self.path(("designs", "maya_1")), "fields": ROW}}]
            return [{"readTime": TIME}]
        assert route == ":batchGet"
        assert body["mask"] == {"fieldPaths": ["state"]}
        results = [{"missing": name, "readTime": TIME} for name in body["documents"]]
        if self.explicit_owner_visibility:
            name = self.path(("communityVectorOwnerVisibility", "maya"))
            i = body["documents"].index(name)
            results[i] = {"found": {"name": name, "fields": fields({"state": "visible"})}, "readTime": TIME}
        if self.pending:
            results[0] = {"found": {"name": body["documents"][0]}, "readTime": TIME}
        return results[:-1] if self.omit else results


class TrustedSourceTest(unittest.TestCase):
    def test_a_published_vector_and_authoritative_empty_expert(self):
        self.assertEqual(read_verified_sources(Fake(), "exact-transaction"),
                         ([{"sourceId": "maya_1", "publishedAt": TIME}], [], True, True))

    def test_erasure_fence_omits_candidate(self):
        fake = Fake()
        fake.pending = True
        self.assertEqual(read_verified_sources(fake, "exact-transaction"), ([], [], True, True))

    def test_omitted_fence_observation_invalidates_snapshot(self):
        fake = Fake()
        fake.omit = True
        with self.assertRaises(Unavailable):
            read_verified_sources(fake, "exact-transaction")

    def test_projection_binds_observed_presence_privately(self):
        fake = Fake()
        fake.explicit_owner_visibility = True
        vectors, experts, vc, ec = read_verified_sources(fake, "exact-transaction", include_presence=True)
        presence = {"vector": False, "owner": True}
        self.assertEqual(vectors[0]["visibility"], presence)
        manifest, metadata, bindings = plan(vectors, experts, cutoff=TIME, vector_complete=vc,
                                            expert_complete=ec, require_presence=True)
        ident, = manifest["ids"]
        self.assertEqual(bindings[ident]["visibility"], presence)
        self.assertEqual(set(metadata[ident]), {"kind", "publishedAt"})
        vectors[0]["visibility"]["owner"] = "true"
        with self.assertRaises(Unavailable):
            plan(vectors, experts, cutoff=TIME, vector_complete=vc, expert_complete=ec,
                 require_presence=True)
