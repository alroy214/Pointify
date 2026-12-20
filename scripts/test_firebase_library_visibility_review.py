import unittest
from hashlib import sha256

import firebase_library_visibility_review as gate
from firestore_server import Document, fields, native_erasure_operation_path

TX = "fixture-transaction"
AT = "2026-01-01T00:00:00Z"
UID = "SyntheticOwner"
KEY = sha256(UID.encode()).hexdigest()
JOB = KEY + "-toy"
PUB = sha256(JOB.encode()).hexdigest()
REG = ("designs", UID + "_1")
EXP = ("expertV2PublicMedia", PUB)
GEN = ("communityAccountErasureAccountGenerations", UID)
POINTER = {"shape": "Arrow", "fill": -1, "outline": -16777216, "size": 28,
           "stroke": 1.5, "opacity": 1, "x": 0, "y": 0}


class Store:
    prefix = gate.PREFIX

    def __init__(self):
        self.catalog = {
            REG: {"status": "published", "ownerUid": UID, "hasImage": False, "version": 1, "pointer": POINTER},
            EXP: {"status": "published", "ownerKey": KEY},
        }
        self.sidecars = {
            ("config", "community"): {"enabled": True, "publicReadEnabled": True},
            ("config", "communityGallery"): {"enabled": True},
            ("expertV2PrivateReviews", JOB): {"ownerUid": UID},
            GEN: {"createdAtMs": 1},
        }
        self.provided = {}
        self.duplicate_job = False

    def path(self, path):
        return self.prefix + "/" + "/".join(path)

    def transact(self, fn, *, read_only):
        assert read_only is True
        result, writes = fn(TX)
        assert writes == []
        return result

    def request(self, method, suffix, body):
        assert (method, suffix, body["transaction"]) == ("POST", ":runQuery", TX)
        query = body["structuredQuery"]
        collection = query["from"][0]["collectionId"]
        if collection == "expertV2TrustedJobs":
            reply = {"readTime": AT, "document": {
                "name": self.path((collection, JOB)),
                "fields": fields({"status": "published", "publicationId": PUB, "owner": KEY}),
            }}
            return [reply, reply] if self.duplicate_job else [reply]
        if "startAt" in query:
            return [{"readTime": AT}]
        matches = sorted((p, d) for p, d in self.catalog.items() if p[0] == collection and d["status"] == "published")
        return [{"readTime": AT, "document": {"name": self.path(p), "fields": fields(d),
                                             "createTime": AT, "updateTime": AT}}
                for p, d in matches] or [{"readTime": AT}]

    def read(self, tx, *paths, mask, require_complete):
        assert tx == TX and require_complete is True
        out = []
        for p in paths:
            item = self.provided.get(p, self.catalog.get(p, self.sidecars.get(p)))
            out.append(None if item is None else Document(AT, {k: v for k, v in item.items() if k in mask}))
        return out


def run(db):
    return gate.review_library_visibility_counts(db, enabled=True, clock=lambda: 0)


class VisibilityTest(unittest.TestCase):
    def test_current_regular_and_expert_private_data_stays_inside(self):
        self.assertEqual({"designs": 1, "expertV2PublicMedia": 1}, run(Store()))

    def test_known_expert_hide_regular_delete_and_owner_hide(self):
        db = Store()
        db.catalog[EXP]["publicationVisibility"] = "hidden"
        del db.catalog[REG]
        self.assertEqual({"designs": 0, "expertV2PublicMedia": 0}, run(db))
        db = Store()
        db.sidecars["communityVectorOwnerVisibility", UID] = {"state": "hidden"}
        self.assertEqual({"designs": 0, "expertV2PublicMedia": 0}, run(db))

    def test_fence_positive_exclusion(self):
        db = Store()
        _, key = native_erasure_operation_path(UID)
        db.sidecars["communityAccountErasureOwnerFences", key] = {"state": "active"}
        self.assertEqual({"designs": 0, "expertV2PublicMedia": 0}, run(db))

    def test_missing_required_review_or_generation_aborts_both(self):
        for missing in (("expertV2PrivateReviews", JOB), GEN):
            db = Store()
            del db.sidecars[missing]
            with self.assertRaises(gate.Unavailable):
                run(db)

    def test_revision_disagreement_and_duplicate_attribution_fail(self):
        db = Store()
        db.provided[REG] = None
        with self.assertRaises(gate.Unavailable):
            run(db)
        db = Store()
        db.duplicate_job = True
        with self.assertRaises(gate.Unavailable):
            run(db)

    def test_wrong_owner_and_old_incarnation_fail_closed(self):
        db = Store()
        db.catalog[REG]["ownerUid"] = "DifferentFixtureOwner"
        with self.assertRaises(gate.Unavailable):
            run(db)
        db = Store()
        db.sidecars[GEN]["createdAtMs"] = 1_800_000_000_000
        with self.assertRaises(gate.Unavailable):
            run(db)
