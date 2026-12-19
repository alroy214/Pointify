"""Check private binding migration and atomic replacement without a live write."""
from types import SimpleNamespace
import unittest

from firebase_gallery_catalog import Unavailable
from firebase_gallery_projection import token, write_preview_projection
from firestore_server import Firestore, Timestamp

STAMP = "2026-12-18T00:00:00Z"
CUTOFF = "2026-12-19T00:00:00Z"
VEC = "fixture_1"
EXP = "a" * 64
VEC_ID = token("vector", VEC, STAMP)
EXP_ID = token("expert", EXP, STAMP)
RETIRED = "f" * 64
INDEX = ("communityGalleryCandidates", "latest")
PREFIX = "projects/pointify-community-preview/databases/(default)/documents"


class MemoryTransaction:
    prefix = PREFIX

    def __init__(self):
        self.docs = {
            INDEX: {"schema": 1, "ids": [RETIRED, VEC_ID]},
            ("communityGalleryEntries", RETIRED): {"kind": "expert"},
            ("communityGalleryBindings", RETIRED): {"kind": "expert"},
            ("communityGalleryBindings", VEC_ID): {"kind": "vector", "sourceId": VEC},
        }
        self.commits = []

    def path(self, parts):
        return self.prefix + "/" + "/".join(parts)

    def read(self, tx, *paths, require_complete=False):
        if tx != "exact" or not require_complete:
            raise AssertionError("out-of-snapshot read")
        return [SimpleNamespace(fields=self.docs[path]) if path in self.docs else None for path in paths]

    def write(self, path, fields):
        return {"write": path, "fields": fields}

    def transact(self, callback, *, read_only):
        summary, changes = callback("exact")
        assert not read_only or not changes
        if changes:
            projected = dict(self.docs)
            for change in changes:
                if "delete" in change:
                    path = tuple(change["delete"].removeprefix(self.prefix + "/").split("/"))
                    projected.pop(path, None)
                else:
                    projected[change["write"]] = change["fields"]
            self.docs = projected
            self.commits.append(changes)
        return summary


def candidates(tx, *, expert=True):
    assert tx == "exact"
    vectors = [{"sourceId": VEC, "publishedAt": STAMP,
                "visibility": {"vector": False, "owner": True}}]
    experts = [{"sourceId": EXP, "publishedAt": STAMP, "ownerUid": "fixture",
                "visibility": {"vector": False, "owner": False, "expert": True}}] if expert else []
    return vectors, experts, True, True


class ProjectionMigrationTest(unittest.TestCase):
    def test_legacy_upgrade_and_repeated_apply_preserve_exact_visibility_binding(self):
        db = MemoryTransaction()
        write_preview_projection(db, candidates, cutoff=CUTOFF, apply=True)
        self.assertFalse(any((collection, RETIRED) in db.docs for collection in
                             ("communityGalleryEntries", "communityGalleryBindings")))
        self.assertEqual(db.docs[INDEX], {"schema": 1, "ids": [VEC_ID, EXP_ID]})
        self.assertEqual(db.docs["communityGalleryBindings", VEC_ID]["visibility"],
                         {"vector": False, "owner": True})
        self.assertEqual(db.docs["communityGalleryBindings", EXP_ID]["visibility"],
                         {"vector": False, "owner": False, "expert": True})
        self.assertEqual(db.docs["communityGalleryEntries", VEC_ID],
                         {"kind": "vector", "publishedAt": Timestamp(STAMP)})
        previous = dict(db.docs)
        repeated = write_preview_projection(db, candidates, cutoff=CUTOFF, apply=True)
        self.assertEqual(db.docs, previous)
        self.assertEqual(repeated["writes"], 0)
        self.assertEqual(len(db.commits), 1)
        db.docs["communityGalleryBindings", VEC_ID]["visibility"]["owner"] = 1
        repaired = write_preview_projection(db, candidates, cutoff=CUTOFF, apply=True)
        self.assertEqual(repaired["writes"], 1)
        self.assertIs(db.docs["communityGalleryBindings", VEC_ID]["visibility"]["owner"], True)
        write_preview_projection(db, lambda tx: candidates(tx, expert=False),
                                 cutoff=CUTOFF, apply=True)
        self.assertEqual(db.docs[INDEX]["ids"], [VEC_ID])
        self.assertFalse(any((collection, EXP_ID) in db.docs for collection in
                             ("communityGalleryEntries", "communityGalleryBindings")))

    def test_legacy_writer_cannot_republish_without_presence(self):
        db = MemoryTransaction()
        previous = dict(db.docs)
        def missing(tx):
            vectors, experts, vc, ec = candidates(tx)
            vectors[0].pop("visibility")
            return vectors, experts, vc, ec
        with self.assertRaises(Unavailable):
            write_preview_projection(db, missing, cutoff=CUTOFF, apply=True)
        self.assertEqual(db.docs, previous)
        self.assertEqual(db.commits, [])

class ProjectionBatchReadTest(unittest.TestCase):
    def test_only_attested_missing_rows_are_treated_as_missing(self):
        db = object.__new__(Firestore)
        db.prefix = PREFIX
        name = db.path(INDEX)
        db.request = lambda *_: [{"missing": name, "readTime": STAMP}]
        self.assertEqual(db.read("exact", INDEX, require_complete=True), [None])
        for payload in ([], [{"missing": name}], [{"missing": name + "x", "readTime": STAMP}],
                        [{"missing": name, "found": {}, "readTime": STAMP}]):
            with self.subTest(payload=payload), self.assertRaises(ValueError):
                db.request = lambda *_: payload
                db.read("exact", INDEX, require_complete=True)
        db.request = lambda *_: [{"found": {"name": name, "updateTime": STAMP}, "readTime": STAMP}]
        self.assertEqual(db.read("exact", INDEX, require_complete=True)[0].fields, {})
