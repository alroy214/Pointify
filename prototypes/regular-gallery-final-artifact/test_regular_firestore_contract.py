"""Synthetic trusted read tests. No network, Firebase credentials, or commits."""
from dataclasses import replace
from hashlib import sha256
import unittest

from firebase_gallery_vector import Unavailable
from firestore_server import Document, Firestore, Timestamp, native_erasure_operation_path
from regular_firestore_contract import (
    PREFIX, VerifiedRegularOwner, observe_regular_first_publication, prepare_regular_first_writes,
    render_observed_regular, resolve_regular_links,
)
from test_regular_commit_prepare import before, fixture_render

UID = "synthetic_owner"
NONCE = "a" * 64
GENERATION = 1_766_188_800_000
VERSION = "2026-12-20T00:00:00.123Z"
LATER = "2026-12-20T00:00:00.124Z"
ACTOR = VerifiedRegularOwner(UID, GENERATION // 1000 + 60, True)


class FakeTrustedSnapshot:
    prefix = PREFIX
    path = Firestore.path
    write = Firestore.write

    def __init__(self):
        stamp = Timestamp(VERSION)
        head = {"schema": 1, "operationId": NONCE, "committedAt": stamp}
        self.source = before().source.fields | {"ownerUid": UID, "slot": "1",
                                               "publishedAt": stamp, "updatedAt": stamp}
        self.rows = {
            ("regularGalleryHeads", UID + "_1"): Document(VERSION, head),
            ("regularGalleryOperations", NONCE): Document(VERSION, head | {"designId": UID + "_1", "action": "publish"}),
            ("designs", UID + "_1"): Document(VERSION, self.source),
            ("communityAccountErasureAccountGenerations", UID): Document(VERSION, {"createdAtMs": GENERATION}),
            ("config", "community"): Document(VERSION, {"enabled": True, "writesEnabled": True, "publicReadEnabled": True}),
        }
        self.seen = []

    def read(self, transaction, *paths, require_complete):
        assert require_complete is True
        self.seen.append((transaction, paths))
        return [self.rows.get(path) for path in paths]


def initial(db, actor=ACTOR, enabled=True):
    return observe_regular_first_publication(db, "render-read", actor, slot=1, candidate_nonce=NONCE, enabled=enabled)


def fresh(db, prepared):
    return prepare_regular_first_writes(db, "commit-read", ACTOR, prepared,
                                        slot=1, candidate_nonce=NONCE, enabled=True)


class RegularFirestoreContractTests(unittest.TestCase):
    def test_exact_private_paths_and_sdk_create_only_writes(self):
        db = FakeTrustedSnapshot()
        observed = initial(db)
        prepared = render_observed_regular(observed, render_png=fixture_render, enabled=True)
        out = fresh(db, prepared)
        links = resolve_regular_links(UID + "_1", GENERATION, NONCE, VERSION)
        self.assertEqual(observed.links, links)
        self.assertEqual([w["update"]["name"] for w in out],
                         [db.path(p) for p in (links.final, links.pointer, links.png)])
        self.assertTrue(all(w["currentDocument"] == {"exists": False} for w in out))
        self.assertTrue(all(UID not in w["update"]["name"] and NONCE not in w["update"]["name"] for w in out))
        self.assertEqual([token for token, _ in db.seen],
                         ["render-read", "render-read", "commit-read", "commit-read"])
        self.assertEqual(links.final[0], "regularGalleryFinalOperations")
        self.assertEqual(links.pointer[0], "regularGalleryCurrent")
        self.assertEqual(links.png[0], "regularGalleryCanonicalPng")

    def test_default_off_unverified_and_wrong_account_have_no_reads(self):
        for actor, enabled in ((ACTOR, False), (replace(ACTOR, email_verified=False), True)):
            db = FakeTrustedSnapshot()
            with self.assertRaises(Unavailable):
                initial(db, actor, enabled)
            self.assertEqual(db.seen, [])
        with self.assertRaises(Unavailable):
            initial(FakeTrustedSnapshot(), replace(ACTOR, uid="neighbor"))

    def test_stale_account_erasure_and_receipt_version_are_rejected(self):
        db = FakeTrustedSnapshot()
        with self.assertRaises(Unavailable):
            initial(db, replace(ACTOR, auth_time_seconds=GENERATION // 1000 - 1))
        name = native_erasure_operation_path(UID)
        db.rows[(name[0], name[1].upper())] = Document(VERSION, {"state": "pending"})
        with self.assertRaises(Unavailable):
            initial(db)
        db = FakeTrustedSnapshot()
        path = ("regularGalleryOperations", NONCE)
        db.rows[path] = Document(LATER, db.rows[path].fields)
        with self.assertRaises(Unavailable):
            initial(db)

    def test_rechecks_visibility_and_versions_between_render_and_prepare(self):
        db = FakeTrustedSnapshot()
        owner = sha256(UID.encode("ascii")).hexdigest()
        key = ("communityAccountVisibility", owner)
        db.rows[key] = Document(VERSION, {"state": "visible"})
        rendered = render_observed_regular(initial(db), render_png=fixture_render, enabled=True)
        for state in ("hidden", "visible"):
            db.rows[key] = Document(LATER, {"state": state})
            with self.subTest(state=state), self.assertRaises(Unavailable):
                fresh(db, rendered)

    def test_key_incarnation_and_server_operation_are_domain_separated(self):
        first = resolve_regular_links(UID + "_1", GENERATION, NONCE, VERSION)
        later = resolve_regular_links(UID + "_1", GENERATION, NONCE, LATER)
        republished = resolve_regular_links(UID + "_1", GENERATION, "b" * 64, VERSION)
        self.assertEqual(first.pointer, later.pointer)
        self.assertNotEqual(first.final, later.final)
        self.assertNotEqual(first.pointer, republished.pointer)
        self.assertNotEqual(first.work.incarnation, first.work.operation)
        self.assertNotEqual(first.work.publication_key, first.work.operation)


if __name__ == "__main__":
    unittest.main()
