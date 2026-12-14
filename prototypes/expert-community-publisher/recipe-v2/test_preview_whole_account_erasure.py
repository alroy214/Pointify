"""Offline contract tests; none of the observations are live readiness evidence."""
import unittest

from account_erasure import DATA_PHASES, Lease, Page, Phase, Progress, Rejected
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
