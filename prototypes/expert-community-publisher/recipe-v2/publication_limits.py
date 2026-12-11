"""Preview recipe-publication policy; call within trusted Firestore transactions.

No end-user code writes the counters. A provider budget is an independent
trusted availability input, not an assertion from an Android client.
"""
from dataclasses import dataclass
from datetime import datetime, timezone

from render_lease import Provider

MAX_PRIMARY_ACCOUNT_DAY = 25
MAX_PRIMARY_GLOBAL_DAY = 200
MAX_ACCOUNT_DAY = 100
MAX_GLOBAL_RENDER_DAY = 500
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
    primary_day: int
    provider: Provider | None


def reserve_render(
    account_day: int,
    render_day: int,
    primary_day: int,
    *,
    verified_email: bool,
    logical_request_already_charged: bool,
    attempt_already_started: bool,
    primary_available: bool,
    failover: bool = False,
) -> RenderReservation:
    """The first 25 requests per account prefer primary while both its budgets allow."""
    _count(account_day, MAX_ACCOUNT_DAY)
    _count(render_day, MAX_GLOBAL_RENDER_DAY)
    _count(primary_day, min(MAX_PRIMARY_GLOBAL_DAY, render_day))
    if verified_email is not True:
        raise PermissionError("verified email required")
    if attempt_already_started:
        return RenderReservation(account_day, render_day, primary_day, None)
    if render_day >= MAX_GLOBAL_RENDER_DAY:
        raise LimitReached("community daily render limit")
    if not logical_request_already_charged and account_day >= MAX_ACCOUNT_DAY:
        raise LimitReached("account daily publication-request limit")
    primary = (not failover and primary_available and account_day < MAX_PRIMARY_ACCOUNT_DAY
               and primary_day < MAX_PRIMARY_GLOBAL_DAY)
    return RenderReservation(
        account_day + int(not logical_request_already_charged),
        render_day + 1,
        primary_day + int(primary),
        Provider.PRIMARY if primary else Provider.BACKUP,
    )


def change_active_count(current: int, *, was_public: bool, becomes_public: bool) -> int:
    """Apply once in the canonical publication/hide transaction, with exact previous visibility."""
    _count(current, MAX_ACTIVE)
    if was_public and current == 0:
        raise ValueError("publication counter requires reconciliation")
    result = current + int(becomes_public) - int(was_public)
    if result > MAX_ACTIVE:
        raise LimitReached("account active-publication limit")
    return result
