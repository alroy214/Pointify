"""Trusted routing policy. Persist each route transition before doing provider I/O."""
from dataclasses import dataclass
from enum import Enum

from publication_limits import RenderReservation, reserve_render
from render_lease import Provider


class Route(Enum):
    NEW = "new"
    BACKUP_QUEUED = "backup_queued"


@dataclass(frozen=True)
class Dispatch:
    route: Route
    reservation: RenderReservation | None
    generation: int | None = None


def route_request(
    route: Route, account_day: int, render_day: int, primary_day: int, *,
    verified_email: bool, primary_available: bool, backup_ready: bool,
    request_already_charged: bool = False, must_fail_over: bool = False,
) -> Dispatch:
    """Primary renders right away; only backup can wait in the queue.

    The caller persists a returned reservation together with a fenced lease.
    Queueing itself does not count as a render start. No provider call is
    made until that transaction commits.
    """
    if route not in (Route.NEW, Route.BACKUP_QUEUED):
        raise ValueError("invalid trusted route")
    reservation = reserve_render(
        account_day, render_day, primary_day,
        verified_email=verified_email,
        logical_request_already_charged=request_already_charged,
        attempt_already_started=False,
        primary_available=primary_available,
        failover=must_fail_over or route is Route.BACKUP_QUEUED,
    )
    if reservation.provider is Provider.PRIMARY:
        return Dispatch(Route.NEW, reservation)
    return Dispatch(Route.BACKUP_QUEUED, reservation if backup_ready else None)
