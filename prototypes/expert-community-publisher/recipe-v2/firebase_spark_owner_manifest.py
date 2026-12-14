"""Build versioned, owner-only Firestore manifests for reviewed Preview Expert data.

Input inventory must come from a trusted, consistent read of the proof/media/feed
documents after owner writers are quiesced. This module emits documents but has
no admin transport and does not publish, erase, or authorize anything on its own.
"""
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
import re

from firebase_spark_expert_erasure import ExpertPublication, exact_cleanup_writes

_HEX = re.compile(r"[a-f0-9]{64}")
_MAX_PUBLICATIONS = 200
_PAGE_SIZE = 20

@dataclass(frozen=True)
class ReviewedExpert:
    publication: ExpertPublication
    proof_publication_id: str
    proof_owner_uid: str
    proof_media_sha256: str

def build_owner_manifest(owner_uid: str, manifest_id: str, reviewed, *, now: datetime):
    """Return path -> field dictionaries; publish pages before switching the header.

    Caller generates an unpredictable unique manifest ID, never reuses it, and
    cleans expired manifests via trusted maintenance. The manifest deliberately
    includes none of the global IDs, proof internals, or uploaded media bytes.
    """
    from itertools import islice
    if (not isinstance(owner_uid, str)
            or re.fullmatch(r"[A-Za-z0-9_-]{1,128}", owner_uid) is None
            or not isinstance(manifest_id, str) or _HEX.fullmatch(manifest_id) is None
            or not isinstance(now, datetime) or now.tzinfo is None
            or now.utcoffset() != timedelta(0)):
        raise ValueError("invalid reviewed manifest identity or time")
    entries = tuple(islice(reviewed, _MAX_PUBLICATIONS + 1))
    if len(entries) > _MAX_PUBLICATIONS:
        raise ValueError("review scope exceeds bounded manifest")
    rows = {}
    for evidence in entries:
        item = evidence.publication
        exact_cleanup_writes(item, owner_uid)
        if (evidence.proof_owner_uid != owner_uid
                or evidence.proof_publication_id != item.publication_id
                or evidence.proof_media_sha256 != item.media_sha256
                or item.publication_id in rows):
            raise ValueError("publication provenance is incomplete or duplicated")
        rows[item.publication_id] = {
            "publicationId": item.publication_id,
            "mediaSha256": item.media_sha256,
            "mediaUpdateTime": item.media_update_time,
            "inRecentFeed": item.in_recent_feed,
        }
    records = [rows[key] for key in sorted(rows)]
    common = {"schema": 1, "manifestId": manifest_id,
              "expiresAt": now.astimezone(timezone.utc) + timedelta(minutes=10)}
    root = f"accountErasureExpertManifests/{owner_uid}"
    result = {
        f"{root}/pages/{manifest_id}_{index//_PAGE_SIZE:03d}":
        {**common, "publications": records[index:index + _PAGE_SIZE]}
        for index in range(0, len(records), _PAGE_SIZE)
    }
    result[root] = {**common, "pageCount": len(result), "publicationCount": len(records)}
    return result
