"""Trusted account erasure state machine. Not an HTTP handler; no live adapters."""
from dataclasses import dataclass, replace
from enum import Enum
from hashlib import sha256
import re
from typing import Protocol

PREVIEW = "pointify-community-preview"
FRESH_SECONDS = 300
PAGE_SIZE = 25
MAX_FAILURES = 5
LEASE_SECONDS = 120


class Rejected(Exception):
    pass


class VerificationResidue(Rejected):
    """An authenticated independent observer found data in a known retryable scope."""

    def __init__(self, phase):
        super().__init__("verified account data remains")
        self.phase = phase


class Phase(str, Enum):
    FENCE = "fence"
    PROFILE_HANDLES = "profile_handles"
    OWN_VECTORS = "own_vectors"
    SOCIAL = "social"
    PRIVATE_BACKUP = "private_backup"
    EXPERT_PENDING = "expert_pending"
    EXPERT_PUBLIC = "expert_public"
    VERIFY = "verify"
    AUTH = "auth"


PHASES = tuple(Phase)
DATA_PHASES = PHASES[1:PHASES.index(Phase.VERIFY)]


@dataclass(frozen=True)
class VerifiedIdentity:
    """Constructed only by a trusted, revocation-aware Preview token verifier."""
    uid: str
    project: str
    email_verified: bool
    auth_at: int


@dataclass(frozen=True)
class Progress:
    phase: Phase = Phase.FENCE
    cursor: str | None = None
    failures: int = 0
    not_before: int = 0
    blocked: bool = False


@dataclass(frozen=True)
class Page:
    remaining_cursor: str | None
    examined: int


@dataclass(frozen=True)
class Verification:
    page: Page
    associated_data_found: bool


@dataclass(frozen=True)
class Lease:
    key: str
    token: str
    # The store privately binds this to the authenticated principal at start.
    owner_uid: str
    progress: Progress


class Operations(Protocol):
    """Persist leases/CAS and fence finalization against a competing runner.

    Before the first successful fence, begin() must atomically write an erasing
    intent used by all client/server write lanes. Existing requests are then
    drained/guarded by the backend fence phase. No HTTP route is shipped until
    that contract is implemented. Completion atomically discards the raw UID
    and retains only the minimal, access-controlled, expiring status receipt.
    """
    def begin(self, key: str, uid: str) -> None: ...
    def claim(self, key: str, now: int, lease_seconds: int) -> Lease | None: ...
    def save(self, lease: Lease, progress: Progress) -> bool: ...
    def complete(self, lease: Lease) -> bool: ...


class Cleanup(Protocol):
    """All effects are owner-bound, lease-fenced and idempotent across replay.

    A page sweeps by stable key, never by offset across deleted rows. `verify`
    independently checks every agreed category via a durable bounded cursor.
    The Auth adapter must accept already-absent users on replay. It may not
    delete an unrelated/re-registered identity; pin original Auth creation.
    """
    def fence(self, lease: Lease) -> bool: ...
    def erase_page(self, lease: Lease, phase: Phase, cursor: str | None, limit: int) -> Page: ...
    def verify_page(self, lease: Lease, cursor: str | None, limit: int) -> Verification: ...
    def remove_auth(self, lease: Lease) -> None: ...
    def auth_absent(self, lease: Lease) -> bool: ...


def start(operations: Operations, identity: VerifiedIdentity, *, confirm: bool, now: int) -> str:
    if (confirm is not True or identity.project != PREVIEW or identity.email_verified is not True
            or type(identity.uid) is not str or not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", identity.uid)
            or type(identity.auth_at) is not int or not 0 <= now - identity.auth_at <= FRESH_SECONDS):
        raise Rejected("fresh verified Preview authentication and explicit consent required")
    key = sha256(("pointify-preview-erasure:" + identity.uid).encode("ascii")).hexdigest()
    operations.begin(key, identity.uid)
    return key


def _page(progress: Progress, result: Page) -> Progress:
    candidate = result.remaining_cursor
    if type(result.examined) is not int or not 0 <= result.examined <= PAGE_SIZE:
        raise Rejected("invalid cleanup page")
    if candidate is not None:
        if (type(candidate) is not str or not 0 < len(candidate) <= 512
                or candidate == progress.cursor or result.examined == 0):
            raise Rejected("cleanup cursor not advancing")
        return replace(progress, cursor=candidate, failures=0, not_before=0)
    return Progress(phase=PHASES[PHASES.index(progress.phase) + 1])


def _retry(progress: Progress, now: int) -> Progress:
    failures = progress.failures + 1
    return replace(progress, failures=failures, not_before=now + min(300, 2 ** failures),
                   blocked=failures >= MAX_FAILURES)


def advance(operations: Operations, cleanup: Cleanup, key: str, now: int) -> str:
    """One bounded unit of internal work. Never accepts a public account UID."""
    lease = operations.claim(key, now, LEASE_SECONDS)
    if lease is None:
        return "idle"
    progress = lease.progress
    if progress.blocked or progress.not_before > now:
        raise Rejected("store leased non-runnable operation")
    phase = progress.phase
    try:
        if phase == Phase.FENCE:
            if cleanup.fence(lease) is not True:
                raise Rejected("account write fence is not ready")
            next_progress = Progress(phase=Phase.PROFILE_HANDLES)
        elif phase in DATA_PHASES:
            next_progress = _page(progress, cleanup.erase_page(lease, phase, progress.cursor, PAGE_SIZE))
        elif phase == Phase.VERIFY:
            result = cleanup.verify_page(lease, progress.cursor, PAGE_SIZE)
            if result.associated_data_found is not False:
                raise Rejected("associated account data is not absent")
            next_progress = _page(progress, result.page)
        elif phase == Phase.AUTH:
            # Replay after a lost response can skip the already-absent Auth row.
            if cleanup.auth_absent(lease) is not True:
                cleanup.remove_auth(lease)
            if cleanup.auth_absent(lease) is not True:
                raise Rejected("auth removal not verified")
            return "complete" if operations.complete(lease) else "lease_lost"
        else:
            raise Rejected("unknown phase")
    except VerificationResidue as remaining:
        rewind = getattr(operations, "retry_after_residue", None)
        if phase is Phase.VERIFY and callable(rewind) and remaining.phase in DATA_PHASES:
            return "cleanup_retry_scheduled" if rewind(lease, remaining.phase) else "lease_lost"
        updated = _retry(progress, now)
        if not operations.save(lease, updated):
            return "lease_lost"
        return "blocked" if updated.blocked else "retry"
    except Exception:
        updated = _retry(progress, now)
        if not operations.save(lease, updated):
            return "lease_lost"
        return "blocked" if updated.blocked else "retry"
    return "advanced" if operations.save(lease, next_progress) else "lease_lost"
