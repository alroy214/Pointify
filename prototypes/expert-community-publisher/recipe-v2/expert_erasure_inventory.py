"""Demo-only Expert V2 coverage precheck. Never use as a deletion authorization."""
from dataclasses import dataclass
from hashlib import sha256
import os
import re

from legacy_expert_attribution import (
    DEMO_PROJECT, _JOBS, _JOB, _PUBLIC, _REVIEWS, _UID, _PROOF_FIELDS,
    _attribute, _is_id, _query,
)

MAX_ROWS = 25
_COUNTS = "expertV2PublicationCounts"
_FEED = "expertV2PublicFeed"
_STATES = {"queued", "claimed", "ready", "published"}


@dataclass(frozen=True, slots=True)
class ExpertCoverage:
    status: str
    jobs: tuple[str, ...] = ()
    reviews: tuple[str, ...] = ()
    media: tuple[str, ...] = ()
    recent: tuple[str, ...] = ()
    count_present: bool = False


def precheck(db, verified_uid):
    """Read one demonstrably complete small snapshot, or return no candidate IDs.

    verified_uid must be supplied by an already trusted caller. No route is mounted.
    This covers only these five top-level V2 collections, not slots or quotas.
    """
    host = os.getenv("FIRESTORE_EMULATOR_HOST", "")
    if (not re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host)
            or getattr(db, "url", None) != f"http://{host}/v1/projects/{DEMO_PROJECT}/databases/(default)/documents"):
        return ExpertCoverage("isolated_demo_required")
    if type(verified_uid) is not str or not _UID.fullmatch(verified_uid):
        return ExpertCoverage("unsupported_identity")
    owner = sha256(verified_uid.encode()).hexdigest()

    def inspect(tx):
        return scan(tx), []

    def scan(tx):
        jobs = _query(db, tx, _JOBS, ("owner", "status", "publicationId"), MAX_ROWS + 1)
        reviews = _query(db, tx, _REVIEWS, ("ownerUid",), MAX_ROWS + 1)
        media = _query(db, tx, _PUBLIC, ("status", "ownerKey", *_PROOF_FIELDS), MAX_ROWS + 1)
        feed = _query(db, tx, _FEED, ("ids",), 2)
        if any(len(group) > MAX_ROWS for group in (jobs, reviews, media)):
            return ExpertCoverage("partial_inventory")
        if feed and (len(feed) != 1 or feed[0][0] != "recent"):
            return ExpertCoverage("unsupported_feed_schema")
        ids = feed[0][1].get("ids") if feed else []
        if (type(ids) is not list or len(ids) > 20 or any(not _is_id(x) for x in ids)
                or len(ids) != len(set(ids))):
            return ExpertCoverage("unsupported_feed_schema")

        own_jobs, own_reviews, own_media = set(), set(), set()
        review_paths = {key for key, _ in reviews}
        media_paths = {key for key, _ in media}
        for key, row in jobs:
            match = _JOB.fullmatch(key)
            if not match or row.get("owner") != match[1] or row.get("status") not in _STATES:
                return ExpertCoverage("unsupported_job_schema")
            if match[1] == owner:
                if row["status"] in {"ready", "published"} and key not in review_paths:
                    return ExpertCoverage("missing_job_review")
                if row["status"] == "published":
                    expected = sha256(key.encode()).hexdigest()
                    if row.get("publicationId") != expected or expected not in media_paths:
                        return ExpertCoverage("missing_job_media")
                elif "publicationId" in row:
                    return ExpertCoverage("unsupported_job_schema")
                own_jobs.add(key)
        for key, row in reviews:
            uid = row.get("ownerUid")
            match = _JOB.fullmatch(key)
            if (not match or type(uid) is not str or not _UID.fullmatch(uid)
                    or sha256(uid.encode()).hexdigest() != match[1]):
                return ExpertCoverage("unverified_review_owner")
            if uid == verified_uid:
                own_reviews.add(key)
        for key, row in media:
            if not _is_id(key):
                return ExpertCoverage("unresolved_public_ownership")
            verified = _attribute(db, tx, key, row)
            if verified.owner_key is None:
                return ExpertCoverage("unresolved_public_ownership")
            if verified.owner_key == owner:
                own_media.add(key)
        if not set(ids) <= media_paths:
            return ExpertCoverage("unresolved_feed_reference")
        count, = db.read(tx, (_COUNTS, owner), mask=["active"])
        active = count.fields.get("active") if count is not None else 0
        if type(active) is not int or active != len(own_media):
            return ExpertCoverage("unreconciled_owner_count")
        return ExpertCoverage("covered_snapshot", tuple(sorted(own_jobs)), tuple(sorted(own_reviews)),
                              tuple(sorted(own_media)), tuple(x for x in ids if x in own_media),
                              count is not None)

    try:
        return db.transact(inspect, read_only=True)
    except (RuntimeError, OSError, ValueError, KeyError, TypeError):
        return ExpertCoverage("unavailable_inventory")
