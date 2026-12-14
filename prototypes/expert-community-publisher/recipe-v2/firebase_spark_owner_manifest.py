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

def read_owner_manifest(owner_uid: str, *, read, now: datetime):
    """Read the complete owner-bound generation with authenticated Firebase GETs.

    `read` receives a fixed relative document path and returns typed fields or
    raises. It must use uncached server reads as the same freshly authenticated
    owner. A replaced/incomplete manifest must not authorize a partial page.
    """
    if (not isinstance(owner_uid, str) or re.fullmatch(r"[A-Za-z0-9_-]{1,128}", owner_uid) is None
            or not isinstance(now, datetime) or now.tzinfo is None):
        raise ValueError("invalid manifest reader identity or time")
    root = f"accountErasureExpertManifests/{owner_uid}"
    header = read(root)
    if not isinstance(header, dict):
        raise ValueError("reviewed manifest is unavailable")
    ident = header.get("manifestId")
    expires = header.get("expiresAt")
    pages = header.get("pageCount")
    total = header.get("publicationCount")
    if (header.get("schema") != 1 or not isinstance(ident, str) or _HEX.fullmatch(ident) is None
            or not isinstance(expires, datetime) or expires.tzinfo is None or expires <= now
            or type(total) is not int or not 0 <= total <= _MAX_PUBLICATIONS
            or type(pages) is not int or pages != (total + _PAGE_SIZE - 1)//_PAGE_SIZE):
        raise ValueError("reviewed manifest is incompatible or expired")
    entries = []
    seen = set()
    for i in range(pages):
        page = read(f"{root}/pages/{ident}_{i:03d}")
        if (not isinstance(page, dict) or page.get("schema") != 1
                or page.get("manifestId") != ident or page.get("expiresAt") != expires):
            raise ValueError("reviewed manifest generation changed")
        rows = page.get("publications")
        if type(rows) is not list or len(rows) != min(_PAGE_SIZE,total-i*_PAGE_SIZE):
            raise ValueError("reviewed manifest page is incomplete")
        for row in rows:
            if not isinstance(row, dict) or row.keys() != {
                "publicationId", "mediaSha256", "mediaUpdateTime", "inRecentFeed",
            }:
                raise ValueError("malformed reviewed publication")
            entry = ExpertPublication(row["publicationId"], owner_uid, row["mediaSha256"],
                                      row["mediaUpdateTime"], row["inRecentFeed"])
            exact_cleanup_writes(entry, owner_uid)
            if entry.publication_id in seen:
                raise ValueError("reviewed manifest contains duplicate publications")
            seen.add(entry.publication_id)
            entries.append(entry)
    if read(root) != header:
        raise ValueError("reviewed manifest generation changed")
    return tuple(entries)
