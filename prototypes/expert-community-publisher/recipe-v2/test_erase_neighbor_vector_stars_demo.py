"""Synthetic exact-owned stars; real local transactions and no live Auth."""
import os
from urllib.request import Request, urlopen
import unittest

from account_erasure import LEASE_SECONDS, PREVIEW, Phase, Progress, Rejected, VerifiedIdentity
from erase_neighbor_vector_stars_demo import NeighborVectorStarsDemo, MAX_PARENT_STARS
from erasure_identity import VerifiedErasureAuthentication
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT
from firestore_server import Firestore, Timestamp

A, B, C = "synthetic_a", "synthetic_b", "synthetic_c"
AT = Timestamp("2026-12-13T00:00:00Z")
P1, P2 = ("designs", B + "_1"), ("designs", B + "_2")
star = lambda base, actor: (*base, "stars", actor)


@unittest.skipUnless(os.environ.get("FIRESTORE_EMULATOR_HOST"), "requires disposable demo Firestore")
class NeighborVectorStarsEmulatorTest(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(_DEMO_PROJECT, emulator=True)
        host = os.environ["FIRESTORE_EMULATOR_HOST"]
        with urlopen(Request(f"http://{host}/emulator/v1/projects/{_DEMO_PROJECT}/databases/(default)/documents",
                             method="DELETE"), timeout=5):
            pass
        self.now = 1_799_999_999
        self.generation = (self.now - 300) * 1000
        self.reported = self.generation
        self.quiesced = True
        self.store = FirestoreErasureStore(self.db, demo=True, clock=lambda: self.now)
        identity = VerifiedIdentity(A, PREVIEW, True, self.now - 2)
        self.key = self.store.start_verified(VerifiedErasureAuthentication(identity, self.generation), confirm=True)
        self.adapter = NeighborVectorStarsDemo(
            self.store, lookup_generation=lambda uid: self.reported if uid == A else None,
            writes_quiesced=lambda lease: self.quiesced and lease.owner_uid == A,
        )
        self.parent(P1, count=2)
        self.seed_star(P1, A)
        self.seed_star(P1, C)

    def put(self, path, **fields):
        self.db.request("POST", ":commit", {"writes": [self.db.write(path, fields)]})

    def parent(self, path, count, **extra):
        self.put(path, **(dict(ownerUid=B, slot=path[-1][-1], status="published", rating=count,
                              version=1, hasImage=False, preserve="neighbor content", updatedAt=AT) | extra))

    def seed_star(self, path, actor):
        self.put(star(path, actor), createdAt=AT)

    def read(self, path):
        def plan(tx):
            row, = self.db.read(tx, path)
            return row, []
        return self.db.transact(plan, read_only=True)

    def lease(self, phase=Phase.SOCIAL):
        while True:
            lease = self.store.claim(self.key, self.now, LEASE_SECONDS)
            if lease.progress.phase is phase:
                return lease
            phases = list(Phase)
            self.store.save(lease, Progress(phase=phases[phases.index(lease.progress.phase) + 1]))

    def no_change(self):
        self.assertIsNotNone(self.read(star(P1, A)))
        self.assertEqual(self.read(star(P1, C)).fields, {"createdAt": AT})

    def test_real_paired_CAS_only_removes_authored_star_and_replay_no_decrement(self):
        lease = self.lease()
        parent_before, a_before, c_before = [self.read(x) for x in (P1, star(P1, A), star(P1, C))]
        request = self.db.request
        writes = []
        def capture(method, suffix, body=None):
            if suffix == ":batchGet":
                assert self.db.path(star(P1, C)) not in body["documents"]
            if suffix == ":commit":
                assert "transaction" in body
                writes.extend(body["writes"])
            return request(method, suffix, body)
        self.db.request = capture
        try:
            self.assertIsNone(self.adapter.erase_page(lease).remaining_cursor)
            self.assertIsNone(self.adapter.erase_page(lease).remaining_cursor)
        finally:
            self.db.request = request
        self.assertEqual(len(writes), 2)
        self.assertEqual(writes[0]["updateMask"], {"fieldPaths":["rating"]})
        self.assertEqual(writes[0]["currentDocument"], {"updateTime": parent_before.version})
        self.assertEqual(writes[1], {"delete": self.db.path(star(P1,A)),
                                    "currentDocument":{"updateTime":a_before.version}})
        self.assertEqual(self.read(P1).fields, parent_before.fields | {"rating": 1})
        self.assertEqual(self.read(star(P1,C)), c_before)
        self.assertIsNone(self.read(star(P1,A)))
        self.assertTrue(self.store.save(lease, Progress(phase=Phase.PRIVATE_BACKUP)))

    def test_paged_checkpoint_and_foreign_or_own_design_not_removed_by_this_slice(self):
        own = ("designs", A + "_1")
        self.parent(own, 1, ownerUid=A, status="hidden")
        self.seed_star(own, A)
        self.parent(P2, 1, status="hidden")
        self.seed_star(P2, A)
        lease = self.lease()
        cursor = None
        seen = []
        for _ in range(5):
            page = self.adapter.erase_page(lease, cursor=cursor, limit=1)
            if page.remaining_cursor is None:
                break
            self.assertTrue(cursor is None or page.remaining_cursor > cursor)
            cursor = page.remaining_cursor
            seen.append(cursor)
            self.assertTrue(self.store.save(lease, Progress(phase=Phase.SOCIAL, cursor=cursor)))
            lease = self.lease()
        self.assertEqual(len(seen), 3)
        self.assertEqual(self.read(own).fields["rating"], 1)
        self.assertIsNotNone(self.read(star(own, A)))
        self.assertIsNotNone(self.read(star(P1, C)))
        self.assertIsNone(self.read(star(P1, A)))
        self.assertEqual(self.read(P2).fields["status"], "hidden")
        self.assertEqual(self.read(P2).fields["rating"], 0)

    def test_inconsistent_or_missing_counter_and_orphan_parent_never_partially_write(self):
        lease = self.lease()
        self.seed_star(P2, A)
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        self.no_change()
        self.parent(P2, 1)
        for count in (None, False, 0, 2):
            with self.subTest(count=count):
                self.parent(P2, count)
                with self.assertRaises(Rejected):
                    self.adapter.erase_page(lease)
                self.no_change()
                self.assertEqual(self.read(P1).fields["rating"], 2)
                self.assertIsNotNone(self.read(star(P2, A)))

    def test_descendants_unknown_schema_or_noncanonical_path_refused(self):
        lease = self.lease()
        child = (*star(P1,A), "unknown", "fixture")
        self.put(child, sentinel=True)
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        self.assertIsNotNone(self.read(child))
        self.db.request("POST", ":commit", {"writes": [{"delete": self.db.path(child)}]})
        self.put(star(P1,A), createdAt=AT, unknown=True)
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        self.seed_star(P1, A)
        self.put(("profiles", B, "stars", A), createdAt=AT)
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        self.no_change()
        self.assertEqual(self.read(P1).fields["rating"], 2)

    def test_excessive_parent_scans_writer_and_stale_lease_refuse(self):
        lease = self.lease()
        self.quiesced = False
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        self.quiesced = True
        self.reported += 10
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        self.reported = self.generation
        self.now += LEASE_SECONDS
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        lease = self.lease()
        self.parent(P1, MAX_PARENT_STARS)
        writes = [self.db.write(star(P1, f"synthetic_extra_{k}"), {"createdAt":AT})
                  for k in range(MAX_PARENT_STARS-1)]
        self.db.request("POST", ":commit", {"writes": writes})
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        self.no_change()
        self.assertEqual(self.read(P1).fields["rating"], MAX_PARENT_STARS)
        before = self.db.url
        self.db.url = "https://invalid.example.test"
        try:
            with self.assertRaises(Rejected):
                self.adapter.erase_page(None)
        finally:
            self.db.url = before


if __name__ == "__main__":
    unittest.main()
