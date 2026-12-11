"""Preview recipe-publication policy; call within trusted Firestore transactions.

No end-user code writes the counters. The renderer must claim a job separately
and wait for the transaction to commit before running inference.
"""
from dataclasses import dataclass
from datetime import datetime, timezone

MAX_ACCOUNT_DAY = 25
MAX_GLOBAL_RENDER_DAY = 250
MAX_ACTIVE = 100


class LimitReached(ValueError):
    pass


def utc_day(now: datetime) -> str:
    if now.utcoffset() is None:
        raise ValueError("worker clock must include timezone")
    return now.astimezone(timezone.utc).date().isoformat()


def _count(value: int, limit: int) -> None:
    if type(value) is not int or not 0 <= value <= limit:
        raise ValueError("invalid trusted quota counter")


@dataclass(frozen=True)
class RenderReservation:
    account_day: int
    render_day: int
    run: bool


def reserve_render(
    account_day: int,
    render_day: int,
    *,
    verified_email: bool,
    logical_request_already_charged: bool,
    attempt_already_started: bool,
) -> RenderReservation:
    """Retries keep the user's daily count, but actual new renders use the global budget."""
    _count(account_day, MAX_ACCOUNT_DAY)
    _count(render_day, MAX_GLOBAL_RENDER_DAY)
    if verified_email is not True:
        raise PermissionError("verified email required")
    if attempt_already_started:
        return RenderReservation(account_day, render_day, False)
    if render_day >= MAX_GLOBAL_RENDER_DAY:
        raise LimitReached("community daily render limit")
    if not logical_request_already_charged and account_day >= MAX_ACCOUNT_DAY:
        raise LimitReached("account daily publication-request limit")
    return RenderReservation(account_day + int(not logical_request_already_charged), render_day + 1, True)


def change_active_count(
    current: int,
    *,
    was_public: bool,
    becomes_public: bool,
) -> int:
    """Apply once in the canonical publication/hide transaction, with exact previous visibility."""
    _count(current, MAX_ACTIVE)
    if was_public and current == 0:
        raise ValueError("publication counter requires reconciliation")
    result = current + int(becomes_public) - int(was_public)
    if result > MAX_ACTIVE:
        raise LimitReached("account active-publication limit")
    return result
