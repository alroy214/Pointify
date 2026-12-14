
"""Preview whole-account data coordinator; leaves Auth to the one-shot handoff.

Uses FirestoreErasureStore leases, persisted phase/retry state, and the existing
bounded scope workers. The data runner never claims the terminal phase. No
scope defaults to clear, and a synthetic cleanup is not an absence observer.
"""
from dataclasses import dataclass
from enum import Enum
import time

from account_erasure import DATA_PHASES, Page, Phase, Rejected, Verification, VerificationResidue, advance
from preview_terminal_ready import COMPLETE_OWNER_SCOPE, VerifiedCompleteAbsence

_RETRY_PHASE = {
    "profile_handle_and_social": Phase.PROFILE_HANDLES,
    "vector_roots_and_descendants": Phase.OWN_VECTORS,
    "curated_entitlements_and_board": Phase.PROFILE_HANDLES,
    "current_and_legacy_expert_public_private": Phase.PROFILE_HANDLES,
    "expert_recipes_quotas_and_lineage": Phase.PROFILE_HANDLES,
    "private_cloud_backup": Phase.PRIVATE_BACKUP,
    "known_external_public_reads": Phase.EXPERT_PUBLIC,
}

class ScopeState(Enum):
    ABSENT = "absent"
    PRESENT = "present"
    UNVERIFIABLE = "unverifiable"

@dataclass(frozen=True, slots=True)
class ScopeObservation:
    scope: str
    operation: str
    generation: int
    checked_at: int
    state: ScopeState

class _DataOperations:
    def __init__(self, store):
        self._store = store

    def claim(self, key, now, lease_seconds):
        return self._store.claim_data(key, now, lease_seconds)

    def save(self, lease, progress):
        return self._store.save(lease, progress)

    def retry_after_residue(self, lease, phase):
        return self._store.retry_after_residue(lease, phase)

    def complete(self, lease):
        raise Rejected("only the separately authorized terminal worker may complete")

class WholeAccountDataErasure:
    """Compose trusted scope workers with separately supplied fresh observers.

    `scope_observers` is an immutable deployment binding, never request data.
    Each observer reads complete scope under the supplied transaction/fence;
    external public delivery observers must independently check deployed routes
    (catalog, direct links and controlled caches), not only Firestore rows.
    Implementations that cannot observe any part of a scope must return
    UNVERIFIABLE. This class has no Auth mutation or live route.
    """
    def __init__(self, store, *, phase_workers, scope_observers, writer_fence,
                 current_generation=None, clock=time.time):
        if (set(phase_workers) != set(DATA_PHASES)
                or set(scope_observers) != COMPLETE_OWNER_SCOPE
                or not callable(writer_fence)
                or not all(callable(observer) for observer in scope_observers.values())
                or not all(callable(worker) for worker in phase_workers.values())):
            raise Rejected("whole-account coverage cannot be established")
        self._store = store
        self._ops = _DataOperations(store)
        self._workers = dict(phase_workers)
        self._observers = dict(scope_observers)
        self._fence = writer_fence
        self._clock = clock
        self._current_generation = current_generation

    def fence(self, lease):
        return self._fence(lease) is True

    def erase_page(self, lease, phase, cursor, limit):
        if phase is not lease.progress.phase or not self.fence(lease):
            raise Rejected("data phase is not fenced")
        # Each existing worker must validate the same lease in its own write transaction.
        return self._workers[phase](lease, cursor, limit)

    def inspect_terminal_absence(self, db, tx, lease, generation):
        """Callback for PreviewTerminalReadyHandoff, also used at VERIFY."""
        if (db is not self._store._db or type(generation) is not int or generation <= 0
                or lease.progress.phase not in (Phase.VERIFY, Phase.AUTH)
                or self._store.assert_current_in_transaction(tx, lease) != generation
                or not self.fence(lease)):
            raise Rejected("whole-account verification fence is unavailable")
        observed_times = []
        for scope in sorted(COMPLETE_OWNER_SCOPE):
            observation = self._observers[scope](db, tx, lease, generation)
            now = int(self._clock())
            if (type(observation) is not ScopeObservation or observation.scope != scope
                    or observation.operation != lease.key
                    or type(observation.generation) is not int or observation.generation != generation
                    or type(observation.checked_at) is not int or not 0 <= now - observation.checked_at <= 15
                    or observation.state not in (ScopeState.ABSENT, ScopeState.PRESENT)):
                raise Rejected("whole-account scope not independently verified")
            if observation.state is ScopeState.PRESENT:
                raise VerificationResidue(_RETRY_PHASE[scope])
            observed_times.append(observation.checked_at)
        now = int(self._clock())
        if (any(not 0 <= now - checked_at <= 15 for checked_at in observed_times)
                or self._store.assert_current_in_transaction(tx, lease) != generation
                or not self.fence(lease)):
            raise Rejected("whole-account verification fence changed")
        return VerifiedCompleteAbsence(lease.key, generation, now, COMPLETE_OWNER_SCOPE, True)

    def verify_page(self, lease, cursor, limit):
        if cursor is not None:
            raise Rejected("complete absence must be independently rechecked together")
        db = self._store._db
        def plan(tx):
            generation = self._store.assert_current_in_transaction(tx, lease)
            self.inspect_terminal_absence(db, tx, lease, generation)
            return Verification(Page(None, 0), False), []
        return db.transact(plan, read_only=True)

    def remove_auth(self, lease):
        raise Rejected("data coordinator has no Auth permission")

    def auth_absent(self, lease):
        raise Rejected("data coordinator has no Auth permission")

    def accept(self, verified, *, confirm):
        return self._store.accept_verified(verified, confirm=confirm)

    def step(self, key, now):
        if callable(self._current_generation):
            try:
                self._store.promote_requested(key, self._current_generation)
            except Rejected:
                self._store.defer_requested(key)
                return "request_waiting_for_fence"
        return advance(self._ops, self, key, now)
