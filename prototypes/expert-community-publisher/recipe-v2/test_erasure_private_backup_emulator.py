"""Use only synthetic UID/documents on the disposable Firestore emulator."""
import os
import unittest
from uuid import uuid4

from account_erasure import LEASE_SECONDS, PREVIEW, Phase, Progress, Rejected, VerifiedIdentity
from erasure_identity import VerifiedErasureAuthentication
from erasure_private_backup import PrivateBackupErasure
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT
from firestore_server import Firestore, Timestamp


@unittest.skipUnless(os.environ.get("FIRESTORE_EMULATOR_HOST"), "requires a disposable demo emulator")
class PrivateBackupErasureEmulatorTest(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(_DEMO_PROJECT, emulator=True)
        self.now = 1_799_999_999
        self.owner = "backup_fake_owner_" + uuid4().hex
        self.other = "backup_fake_other_" + uuid4().hex
        self.generation = (self.now - 600) * 1000 + 50
        identity = VerifiedIdentity(self.owner, PREVIEW, True, self.now - 2)
        self.store = FirestoreErasureStore(self.db, demo=True, clock=lambda: self.now)
        self.key = self.store.start_verified(VerifiedErasureAuthentication(identity, self.generation), confirm=True)
        self.parent = ("pointifyPrivateBackups", self.owner)
        self.snapshot = (*self.parent, "snapshots", "current")
        self.other_snapshot = ("pointifyPrivateBackups", self.other, "snapshots", "current")
        self.gen_provider = self.generation
        self.quiesced = True
        self.adapter = PrivateBackupErasure(
            self.store, lookup_generation=lambda uid: self.gen_provider if uid == self.owner else None,
            writes_quiesced=lambda lease: self.quiesced and lease.owner_uid == self.owner,
        )
        self.payload = {"schema": 1, "revision": 3, "updatedAt": Timestamp("2026-12-13T00:00:00Z"),
                        "payload": b"not a real backup; strictly local synthetic fixture"}
        self.put(self.snapshot, self.payload)
        self.put(self.other_snapshot, self.payload | {"revision": 8})

    def put(self, path, values):
        self.db.request("POST", ":commit", {"writes": [self.db.write(path, values)]})

    def read(self, path):
        def work(tx):
            row, = self.db.read(tx, path)
            return row.fields if row else None, []
        return self.db.transact(work, read_only=True)

    def lease(self, phase):
        while True:
            current = self.store.claim(self.key, self.now, LEASE_SECONDS)
            if current.progress.phase is phase:
                return current
            phases = list(Phase)
            self.store.save(current, Progress(phase=phases[phases.index(current.progress.phase) + 1]))

    def assert_no_effects(self):
        self.assertEqual(self.read(self.snapshot), self.payload)
        self.assertEqual(self.read(self.other_snapshot), self.payload | {"revision": 8})

    def test_only_current_owner_leaf_is_deleted_and_replay_is_noop(self):
        lease = self.lease(Phase.PRIVATE_BACKUP)
        # Fail immediately if a payload or unmasked read ever reaches this slice.
        request = self.db.request
        backup_reads = []
        def guarded(method, suffix, body=None):
            if ":batchGet" == suffix and any("pointifyPrivateBackups" in d for d in body.get("documents", [])):
                assert "payload" not in body["mask"]["fieldPaths"]
                backup_reads.append(body["mask"]["fieldPaths"])
            if method == "GET" and "/pointifyPrivateBackups/" in suffix:
                assert "mask.fieldPaths=" in suffix and "payload" not in suffix
                assert self.other not in suffix
                backup_reads.append(suffix)
            if "/pointifyPrivateBackups/" in suffix and suffix.endswith(":runQuery"):
                projected = body["structuredQuery"]["select"]["fields"]
                assert all(f["fieldPath"] != "payload" for f in projected)
                assert self.other not in suffix
                backup_reads.append(projected)
            return request(method, suffix, body)
        self.db.request = guarded
        try:
            self.assertEqual(self.adapter.erase_page(lease).examined, 1)
            self.assertEqual(self.adapter.erase_page(lease).examined, 0)
        finally:
            self.db.request = request
        self.assertGreaterEqual(len(backup_reads), 4)
        self.assertIsNone(self.read(self.snapshot))
        self.assertEqual(self.read(self.other_snapshot), self.payload | {"revision": 8})
        self.assertTrue(self.store.save(lease, Progress(phase=Phase.EXPERT_PENDING)))
        verify = self.lease(Phase.VERIFY)
        self.assertFalse(self.adapter.verify_absence(verify).associated_data_found)

    def test_verifier_reports_leaf_present_without_mutating(self):
        verify = self.lease(Phase.VERIFY)
        self.assertTrue(self.adapter.verify_absence(verify).associated_data_found)
        self.assert_no_effects()

    def test_unknown_root_or_snapshot_siblings_and_child_collection_fail_closed(self):
        lease = self.lease(Phase.PRIVATE_BACKUP)
        unexpected = [
            self.parent,
            (*self.parent, "archive", "orphan"),
            (*self.parent, "snapshots", "legacy"),
            (*self.snapshot, "parts", "one"),
            (*self.parent, "snapshots", "absent", "sub", "child"),
        ]
        for unknown in unexpected:
            with self.subTest(path=unknown):
                self.put(unknown, {"sentinel": 37})
                with self.assertRaises(Rejected):
                    self.adapter.erase_page(lease)
                self.assertEqual(self.read(unknown), {"sentinel": 37})
                self.assert_no_effects()
                self.db.request("POST", ":commit", {"writes": [{"delete": self.db.path(unknown)}]})

    def test_unsupported_schema_or_active_writer_or_wrong_generation_denied(self):
        lease = self.lease(Phase.PRIVATE_BACKUP)
        self.quiesced = False
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        self.quiesced = True
        self.gen_provider += 1000
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        self.assert_no_effects()
        self.gen_provider = self.generation
        invalid = self.payload | {"schema": 99}
        self.put(self.snapshot, invalid)
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        self.assertEqual(self.read(self.snapshot), invalid)

    def test_expired_lease_wrong_phase_or_unexpected_cursor_cannot_delete(self):
        lease = self.lease(Phase.FENCE)
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        self.assertTrue(self.store.save(lease, Progress(phase=Phase.PROFILE_HANDLES)))
        lease = self.lease(Phase.PRIVATE_BACKUP)
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease, cursor="not-a-legal-backup-cursor")
        self.now += LEASE_SECONDS
        with self.assertRaises(Rejected):
            self.adapter.erase_page(lease)
        self.assert_no_effects()


if __name__ == "__main__":
    unittest.main()
