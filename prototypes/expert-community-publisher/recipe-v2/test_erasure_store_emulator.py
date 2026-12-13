"""Firebase demo REST and synthetic erasure coordinator effects, no real accounts."""
from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
import os
from threading import Barrier
import unittest
from unittest.mock import Mock
from uuid import uuid4

from account_erasure import (
    LEASE_SECONDS, MAX_FAILURES, PREVIEW, Page, Phase, Progress, Rejected, Verification,
    VerifiedIdentity, advance,
)
from erasure_identity import VerifiedErasureAuthentication
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT, _JOB, _paths
from firestore_server import Firestore


@unittest.skipUnless(os.environ.get("FIRESTORE_EMULATOR_HOST"), "requires a disposable demo emulator")
class ErasureStoreEmulatorTest(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(_DEMO_PROJECT, emulator=True)
        self.clock = 1_799_999_999
        self.uid = "fake_erasure_" + uuid4().hex
        self.unrelated = "unrelated_" + uuid4().hex
        self.created = (self.clock - 300) * 1000 + 23
        self.identity = self.auth()
        self.store = FirestoreErasureStore(self.db, demo=True, clock=lambda: self.clock)
        self.cleanup = Mock()
        self.cleanup.fence.return_value = True
        self.cleanup.erase_page.return_value = Page(None, 0)
        self.cleanup.verify_page.return_value = Verification(Page(None, 0), False)
        self.cleanup.auth_absent.return_value = True

    def auth(self):
        return VerifiedErasureAuthentication(
            identity=VerifiedIdentity(uid=self.uid, project=PREVIEW, email_verified=True, auth_at=self.clock - 15),
            created_at_ms=self.created,
        )

    def read(self, path):
        def plan(tx):
            row, = self.db.read(tx, path)
            return row.fields if row else None, []
        return self.db.transact(plan, read_only=True)

    def write(self, path, fields):
        return self.db.request("POST", ":commit", {"writes": [self.db.write(path, fields)]})

    def vector(self, uid, slot, status):
        path = ("designs", f"{uid}_{slot}")
        self.write(path, {"ownerUid": uid, "slot": str(slot), "status": status, "fixture": 17})
        return path

    def begin(self):
        return self.store.start_verified(self.auth(), confirm=True)

    def claim(self, key):
        return self.store.claim(key, self.clock, LEASE_SECONDS)

    def test_begin_pins_generation_hides_vectors_and_is_idempotent(self):
        visible = self.vector(self.uid, 1, "published")
        draft = self.vector(self.uid, 2, "draft")
        untouched = self.vector(self.unrelated, 1, "published")
        self.write(visible, self.read(visible) | {"accountVisibilityHold": 2})
        with self.assertRaises(Rejected):
            self.store.start_verified(self.identity, confirm=False)
        self.assertEqual(self.read(visible)["status"], "published")
        key = self.begin()
        self.assertEqual(self.begin(), key)
        self.assertEqual(self.read((_JOB, key))["createdAtMs"], self.created)
        self.assertEqual(self.read(visible), {"ownerUid": self.uid, "slot": "1", "status": "hidden", "fixture": 17})
        self.assertEqual(self.read(draft)["status"], "draft")
        self.assertEqual(self.read(untouched)["status"], "published")
        for gate in _paths(self.uid):
            self.assertEqual(self.read(gate), {"state": "erasing", "operation": key})
        with self.assertRaises(Rejected):
            self.store.start_verified(replace(self.auth(), created_at_ms=self.created + 30), confirm=True)

    def test_noncanonical_owned_rows_fail_without_gates(self):
        self.write(("designs", "legacy_" + self.uid), {"ownerUid": self.uid, "slot": "4", "status": "published"})
        with self.assertRaises(Rejected):
            self.begin()
        for path in _paths(self.uid):
            self.assertIsNone(self.read(path))

    def test_concurrent_workers_only_one_wins(self):
        key = self.begin()
        added = Barrier(2)
        def contender():
            added.wait(timeout=5)
            return self.claim(key)
        with ThreadPoolExecutor(2) as pool:
            found = list(pool.map(lambda _: contender(), range(2)))
        self.assertEqual(sum(reply is not None for reply in found), 1)

    def test_expired_or_wrong_owner_cannot_save_or_complete(self):
        key = self.begin()
        first = self.claim(key)
        self.assertNotIn(first.token, self.read((_JOB, key)).values())
        self.assertIsNone(self.claim(key))
        self.clock += LEASE_SECONDS
        self.assertFalse(self.store.save(first, Progress(phase=Phase.PROFILE_HANDLES)))
        second = self.claim(key)
        self.assertNotEqual(first.token, second.token)
        self.assertFalse(self.store.complete(first))
        with self.assertRaises(Rejected):
            self.store.save(replace(second, owner_uid=self.unrelated), Progress(phase=Phase.PROFILE_HANDLES))
        with self.assertRaises(Rejected):
            self.store.complete(second)
        self.assertTrue(self.store.save(second, Progress(phase=Phase.PROFILE_HANDLES)))
        self.assertEqual(self.claim(key).progress.phase, Phase.PROFILE_HANDLES)

    def test_validate_monotone_checkpoints_and_recheck_fence(self):
        key = self.begin()
        self.assertEqual(advance(self.store, self.cleanup, key, self.clock), "advanced")
        lease = self.claim(key)
        generation = self.db.transact(lambda tx: (self.store.assert_current_in_transaction(tx, lease), []), read_only=True)
        self.assertEqual(generation, self.created)
        with self.assertRaises(Rejected):
            self.store.save(lease, Progress(phase=Phase.AUTH))
        self.assertTrue(self.store.save(lease, Progress(phase=Phase.PROFILE_HANDLES, cursor="key.002")))
        next_lease = self.claim(key)
        for old_key in ("key.001", "key.002", "other/record"):
            with self.subTest(old_key=old_key), self.assertRaises(Rejected):
                self.store.save(next_lease, Progress(phase=Phase.PROFILE_HANDLES, cursor=old_key))
        self.write(_paths(self.uid)[0], {"state": "visible"})
        with self.assertRaises(Rejected):
            self.store.save(next_lease, Progress(phase=Phase.OWN_VECTORS))

    def test_retry_schedule_suspends_and_never_executes_cleanup_when_not_ready(self):
        key = self.begin()
        self.cleanup.fence.return_value = False
        for n in range(1, MAX_FAILURES + 1):
            verdict = advance(self.store, self.cleanup, key, self.clock)
            self.assertEqual(verdict, "retry" if n < MAX_FAILURES else "blocked")
            p = self.read((_JOB, key))
            self.assertEqual((p["failures"], p["notBefore"]), (n, self.clock + 2 ** n))
            self.assertIsNone(self.claim(key))
            self.clock += 2 ** n
        self.assertIsNone(self.claim(key))
        self.cleanup.erase_page.assert_not_called()
        self.cleanup.remove_auth.assert_not_called()

    def test_completed_receipt_removes_raw_subject_and_expires_with_both_fences(self):
        key = self.begin()
        for _ in range(list(Phase).index(Phase.AUTH)):
            self.assertEqual(advance(self.store, self.cleanup, key, self.clock), "advanced")
        self.assertEqual(advance(self.store, self.cleanup, key, self.clock), "complete")
        receipt = self.read((_JOB, key))
        self.assertEqual(receipt, {"state": "complete", "expiresAt": self.clock + 7200})
        self.assertFalse(self.store.purge_expired_receipt(self.uid))
        self.assertIsNone(self.claim(key))
        self.clock = receipt["expiresAt"]
        self.assertTrue(self.store.purge_expired_receipt(self.uid))
        self.assertFalse(self.store.purge_expired_receipt(self.uid))
        for path in ((_JOB, key), *_paths(self.uid)):
            self.assertIsNone(self.read(path))

    def test_coordinator_start_uses_store_clock_and_exact_demo_transport(self):
        with self.assertRaises(Rejected):
            FirestoreErasureStore(self.db)
        with self.assertRaises(Rejected):
            self.store.start_verified(replace(self.identity, identity=replace(self.identity.identity, project="wrong")), confirm=True)
        self.clock += 400
        with self.assertRaises(Rejected):
            self.store.start_verified(self.identity, confirm=True)
        self.assertIsNone(self.read(_paths(self.uid)[0]))


if __name__ == "__main__":
    unittest.main()
