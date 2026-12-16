"""Trusted queue state transitions. Persist each result in one Firestore transaction."""
from dataclasses import dataclass, replace
from datetime import datetime, timedelta
from enum import Enum


class Provider(Enum):
    PRIMARY = "primary"
    BACKUP = "backup"


@dataclass(frozen=True)
class Lease:
    generation: int
    provider: Provider
    expires_at: datetime


@dataclass(frozen=True)
class RenderJob:
    primary_tried: bool = False
    backup_tried: bool = False
    lease: Lease | None = None
    completed: bool = False


def claim(
    job: RenderJob, provider: Provider, now: datetime, *, primary_unavailable: bool = False
) -> RenderJob | None:
    """Return a fenced lease or None. The caller reserves budget in this same transaction."""
    if now.utcoffset() is None:
        raise ValueError("expected authoritative timezone-aware worker clock")
    previous = job.lease
    if job.completed or (previous is not None and now < previous.expires_at):
        return None
    if provider is Provider.BACKUP:
        if job.backup_tried or not (job.primary_tried or primary_unavailable):
            return None
    elif provider is Provider.PRIMARY:
        if job.primary_tried or job.backup_tried or primary_unavailable:
            return None
    else:
        raise ValueError("unknown provider")
    counter = 1 if previous is None else previous.generation + 1
    lease = Lease(counter, provider, now + timedelta(minutes=3))
    return replace(job, lease=lease, primary_tried=job.primary_tried or provider is Provider.PRIMARY,
                   backup_tried=job.backup_tried or provider is Provider.BACKUP)


def commit_result(job: RenderJob, lease: Lease, now: datetime) -> RenderJob | None:
    """Reject late results, stale workers, and duplicate completions without another publish."""
    if now.utcoffset() is None:
        raise ValueError("expected authoritative timezone-aware worker clock")
    if job.completed or job.lease != lease or now >= lease.expires_at:
        return None
    return replace(job, completed=True)
