"""Offline contract tests; none of the observations are live readiness evidence."""
import unittest

from account_erasure import DATA_PHASES, PREVIEW, Lease, Page, Phase, Progress, Rejected, VerifiedIdentity
from erasure_identity import VerifiedErasureAuthentication
from erasure_store import FirestoreErasureStore, _JOB, _USER_RECEIPT, _job_key
from preview_terminal_ready import COMPLETE_OWNER_SCOPE
from preview_whole_account_erasure import ScopeObservation, ScopeState, WholeAccountDataErasure

class FixtureStore:
    _db = object()
    generation = 123
    key = "a" * 64

    def __init__(self, phase):
        self.progress = Progress(phase=phase)
        self.saved = 0

    def claim_data(self, key, now, lease_seconds):
        if self.progress.phase is Phase.AUTH or now < self.progress.not_before:
            return None
        return Lease(key, "fixture", "fixture_owner", self.progress)

    def save(self, lease, progress):
        self.progress = progress
        self.saved += 1
        return True

    def assert_current_in_transaction(self, tx, lease):
        return self.generation if lease.key == self.key else None

class WholeAccountErasureTest(unittest.TestCase):
    def coordinator(self, store, *, state=ScopeState.ABSENT, override=None):
        def read(scope, db, tx, lease, generation):
            return ScopeObservation(scope, lease.key, generation, 100,
                                    state if scope == "known_external_public_reads" else ScopeState.ABSENT)
        observers = {scope: (lambda db, tx, lease, g, scope=scope: read(scope, db, tx, lease, g))
                     for scope in COMPLETE_OWNER_SCOPE}
        observers.update(override or {})
        return WholeAccountDataErasure(store, phase_workers={p: lambda *_: Page(None, 0) for p in DATA_PHASES},
                                       scope_observers=observers, writer_fence=lambda _: True, clock=lambda: 100)

    def lease(self, store):
        return Lease(store.key, "fixture", "fixture_owner", store.progress)

    def test_complete_scope_only_when_fresh_and_matching_operation(self):
        store = FixtureStore(Phase.VERIFY)
        ready = self.coordinator(store).inspect_terminal_absence(store._db, object(), self.lease(store), 123)
        self.assertEqual(ready.scopes, COMPLETE_OWNER_SCOPE)
        scope = "private_cloud_backup"
        for key, generation, check_at in [(store.key,124,100), ("b"*64,123,100), (store.key,123,70)]:
            worker = self.coordinator(store, override={scope: lambda *_: ScopeObservation(
                scope, key, generation, check_at, ScopeState.ABSENT)})
            with self.assertRaises(Rejected):
                worker.inspect_terminal_absence(store._db, object(), self.lease(store), 123)

    def test_unverifiable_or_remaining_public_scope_blocks_terminal_proof(self):
        store = FixtureStore(Phase.AUTH)
        for state in (ScopeState.PRESENT, ScopeState.UNVERIFIABLE):
            worker = self.coordinator(store,state=state)
            with self.assertRaises(Rejected):
                worker.inspect_terminal_absence(store._db, object(), self.lease(store), 123)
            self.assertEqual(worker.step(store.key, 100), "idle")
            self.assertEqual(store.saved, 0)

    def test_existing_retry_worker_and_missing_scope_bindings(self):
        store = FixtureStore(Phase.PROFILE_HANDLES)
        worker = self.coordinator(store)
        self.assertEqual(worker.step(store.key, 100), "advanced")
        self.assertIs(store.progress.phase, Phase.OWN_VECTORS)
        with self.assertRaises(Rejected):
            WholeAccountDataErasure(store, phase_workers={}, scope_observers={},
                                    writer_fence=lambda _: True)

    def test_independent_residue_schedules_checkpoint_without_second_consent(self):
        class Db:
            def transact(self, callback, *, read_only=False):
                return callback(object())[0]
        store = FixtureStore(Phase.VERIFY)
        store._db = Db()
        def rewind(lease, phase):
            store.progress = Progress(phase=phase, not_before=104)
            return True
        store.retry_after_residue = rewind
        worker = self.coordinator(store, state=ScopeState.PRESENT)
        self.assertEqual(worker.step(store.key, 100), "cleanup_retry_scheduled")
        self.assertIs(store.progress.phase, Phase.EXPERT_PUBLIC)
        self.assertEqual(worker.step(store.key, 103), "idle")
        self.assertEqual(worker.step(store.key, 104), "advanced")
        self.assertIs(store.progress.phase, Phase.VERIFY)

    def test_real_admission_store_records_request_before_scope_work(self):
        from types import SimpleNamespace
        class Db:
            url = f"https://firestore.googleapis.com/v1/projects/{PREVIEW}/databases/(default)/documents"
            records = {}
            def read(self, tx, *paths):
                return tuple(self.records.get(path) for path in paths)
            def write(self, path, data, **_):
                return path, SimpleNamespace(fields=data, version="fixture")
            def transact(self, callback):
                result, writes = callback(object())
                self.records.update(writes)
                return result
        db = Db()
        store = FirestoreErasureStore(db, clock=lambda: 100)
        uid = "fixture_owner"
        verify = VerifiedErasureAuthentication(VerifiedIdentity(uid, PREVIEW, True, 99), 99_000)
        with self.assertRaises(Rejected):
            store.accept_verified(verify, confirm=False)
        self.assertEqual(db.records, {})
        accepted = store.accept_verified(verify, confirm=True)
        key = accepted.operation
        self.assertEqual(key, _job_key(uid))
        self.assertNotEqual(accepted.receipt, key)
        self.assertEqual(len(accepted.receipt), 64)
        self.assertEqual(set(db.records), {(_JOB, key), (_USER_RECEIPT, accepted.receipt)})
        self.assertEqual(db.records[_USER_RECEIPT,accepted.receipt].fields, {"state": "in_process"})
        self.assertEqual(db.records[_JOB,key].fields["state"], "requested")
        self.assertEqual(store.accept_verified(verify, confirm=True), accepted)
        generation = 98_000
        with self.assertRaises(Rejected):
            store.promote_requested(key, lambda _: generation)
        self.assertTrue(store.defer_requested(key))
        self.assertFalse(store.defer_requested(key))
        self.assertEqual(db.records[_JOB,key].fields["nextPromotionAt"], 102)
        self.assertEqual(db.records[_JOB,key].fields["createdAtMs"], 99_000)
