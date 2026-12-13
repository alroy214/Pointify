"""Actual writes to synthetic leaves only; no live SDK, account or credentials."""
import os
import unittest
from uuid import uuid4

from account_erasure import LEASE_SECONDS, PREVIEW, Phase, Progress, Rejected, VerifiedIdentity
from erase_owned_vector_leaves_demo import OwnedVectorLeafDemo
from erasure_identity import VerifiedErasureAuthentication
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT
from firestore_server import Firestore, Timestamp

AT = Timestamp("2026-12-13T00:00:01Z")


@unittest.skipUnless(os.environ.get("FIRESTORE_EMULATOR_HOST"), "requires disposable demo Firestore")
class VectorLeafDemoTest(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(_DEMO_PROJECT, emulator=True)
        self.now = 1_799_999_999
        self.uid = "demo_leaf_owner_" + uuid4().hex
        self.other = "demo_leaf_neighbor_" + uuid4().hex
        self.generation = (self.now - 99) * 1000
        self.own = ("designs", self.uid + "_1")
        self.neighbor = ("designs", self.other + "_1")
        self.put(self.own, self.row())
        self.put(self.neighbor, self.row(self.other))
        self.store = FirestoreErasureStore(self.db, demo=True, clock=lambda: self.now)
        actor = VerifiedIdentity(self.uid, PREVIEW, True, self.now - 2)
        self.key = self.store.start_verified(VerifiedErasureAuthentication(actor, self.generation), confirm=True)
        self.seen_generation = self.generation
        self.quiesced = True
        self.stage = OwnedVectorLeafDemo(
            self.store, lookup_generation=lambda uid: self.seen_generation if uid == self.uid else None,
            writes_quiesced=lambda lease: self.quiesced and lease.owner_uid == self.uid,
        )

    def row(self, uid=None, slot=1, status="published"):
        return dict(ownerUid=uid or self.uid, slot=str(slot), title=f"Pointer {slot}", description="",
                    category="classic", version=1, pointer=dict(shape="Arrow", fill=-1, outline=-16777216,
                    size=32, stroke=1, opacity=1, x=.25, y=.25), hasImage=False,
                    status=status, rating=0, createdAt=AT, updatedAt=AT)

    def put(self, path, fields):
        self.db.request("POST", ":commit", {"writes": [self.db.write(path, fields)]})

    def delete_fixture(self, path):
        self.db.request("POST", ":commit", {"writes": [{"delete": self.db.path(path)}]})

    def get(self, path):
        def work(tx):
            row, = self.db.read(tx, path)
            return row, []
        return self.db.transact(work, read_only=True)

    def lease(self, phase=Phase.OWN_VECTORS):
        while True:
            token = self.store.claim(self.key, self.now, LEASE_SECONDS)
            if token.progress.phase is phase:
                return token
            phases = list(Phase)
            self.store.save(token, Progress(phase=phases[phases.index(token.progress.phase) + 1]))

    def assert_unchanged(self):
        self.assertEqual(self.get(self.own).fields, self.row(status="hidden"))
        self.assertEqual(self.get(self.neighbor).fields, self.row(self.other))

    def test_exact_update_time_and_owner_leaf_only_replay_then_verify_absence(self):
        second = ("designs", self.uid + "_2")
        self.put(second, self.row(slot=2, status="draft"))
        lease = self.lease()
        expected = {self.db.path(p): self.get(p).version for p in (self.own, second)}
        writes = []
        request = self.db.request
        def capture(method, suffix, body=None):
            if suffix == ":commit":
                assert body["transaction"]
                writes.extend(body["writes"])
            return request(method, suffix, body)
        self.db.request = capture
        try:
            self.assertEqual(self.stage.erase_page(lease).examined, 2)
            self.assertEqual(self.stage.erase_page(lease).examined, 0)
        finally:
            self.db.request = request
        self.assertEqual(len(writes), 2)
        self.assertEqual({w["delete"]: w["currentDocument"]["updateTime"] for w in writes}, expected)
        self.assertIsNone(self.get(self.own))
        self.assertIsNone(self.get(second))
        self.assertEqual(self.get(self.neighbor).fields, self.row(self.other))
        self.assertTrue(self.store.save(lease, Progress(phase=Phase.SOCIAL)))
        result = self.stage.verify_absence(self.lease(Phase.VERIFY))
        self.assertFalse(result.associated_data_found)

    def test_descendant_or_orphan_or_unprocessed_counter_prevents_all_deletion(self):
        lease = self.lease()
        descendants = [
            (*self.own, "stars", self.other),
            (*self.own, "reactions", self.other),
            ("designs", self.uid + "_2", "payload", "legacy_orphan"),
        ]
        for child in descendants:
            with self.subTest(child=child):
                self.put(child, {"fixture": "known synthetic"})
                with self.assertRaises(Rejected):
                    self.stage.erase_page(lease)
                self.assertIsNotNone(self.get(child))
                self.assert_unchanged()
                self.delete_fixture(child)
        second = ("designs", self.uid + "_2")
        self.put(second, self.row(slot=2, status="hidden") | {"rating": 1})
        with self.assertRaises(Rejected):
            self.stage.erase_page(lease)
        self.assert_unchanged()
        self.assertEqual(self.get(second).fields["rating"], 1)

    def test_mixed_owner_legacy_image_status_and_unknown_schema_are_incomplete(self):
        lease = self.lease()
        second = ("designs", self.uid + "_2")
        for item in (self.row(self.other, 2, "hidden"), self.row(slot=2, status="published"),
                     self.row(slot=2, status="hidden") | {"hasImage": True},
                     self.row(slot=2, status="hidden") | {"unknown": 1}):
            with self.subTest(item=item):
                self.put(second, item)
                with self.assertRaises(Rejected):
                    self.stage.erase_page(lease)
                self.assert_unchanged()
                self.assertEqual(self.get(second).fields, item)
        self.delete_fixture(second)
        alias = ("designs", "legacy_" + self.uid)
        self.put(alias, self.row(slot=3, status="hidden"))
        with self.assertRaises(Rejected):
            self.stage.erase_page(lease)
        self.assert_unchanged()

    def test_stale_lease_or_wrong_phase_owner_generation_and_writer_denied(self):
        wrong_phase = self.lease(Phase.FENCE)
        with self.assertRaises(Rejected):
            self.stage.erase_page(wrong_phase)
        self.store.save(wrong_phase, Progress(phase=Phase.PROFILE_HANDLES))
        actual = self.lease()
        self.seen_generation += 10
        with self.assertRaises(Rejected):
            self.stage.erase_page(actual)
        self.seen_generation = self.generation
        self.quiesced = False
        with self.assertRaises(Rejected):
            self.stage.erase_page(actual)
        self.quiesced = True
        self.now += LEASE_SECONDS
        with self.assertRaises(Rejected):
            self.stage.erase_page(actual)
        self.assert_unchanged()

    def test_nonloopback_transport_is_rejected_before_store_read(self):
        before = self.db.url
        self.db.url = "https://invalid.example.test"
        try:
            with self.assertRaises(Rejected):
                self.stage.erase_page(None)
            with self.assertRaises(Rejected):
                OwnedVectorLeafDemo(self.store, lookup_generation=lambda _: 1, writes_quiesced=lambda _: True)
        finally:
            self.db.url = before
        self.assert_unchanged()


if __name__ == "__main__":
    unittest.main()
