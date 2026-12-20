"""Build the bounded Firebase gallery projection from trusted, current read results.

A trusted updater supplies normalized candidates after reading and verifying the
two source catalogs. This module performs no I/O and never enables publication.
"""
from hashlib import sha256
import re
from firebase_gallery_catalog import ID, TIME, Unavailable, timestamp

VECTOR_ID = re.compile(r"[A-Za-z0-9_-]{1,128}_(?:10|[1-9])")
OWNER = re.compile(r"[A-Za-z0-9_-]{1,128}")
LIMIT = 24

def token(kind, source_id, published_at):
    match = TIME.fullmatch(published_at)
    seconds, fraction = match.groups()
    canonical = f"{seconds}.{(fraction or '').ljust(9, '0')}Z"
    return sha256(f"pointify-direct-gallery-v1\n{kind}\n{source_id}\n{canonical}".encode("ascii")).hexdigest()

def plan(vector, expert, *, cutoff, vector_complete, expert_complete, require_presence=False):
    """Return (only-opaque index, exact-GET metadata, private binding write sets)."""
    if vector_complete is not True or expert_complete is not True:
        raise Unavailable()
    if any(type(rows) is not list or len(rows) > LIMIT for rows in (vector, expert)):
        raise Unavailable()
    checkpoint = timestamp(cutoff)
    seen, normalized = set(), []
    for kind, rows in (("vector", vector), ("expert", expert)):
        allowed = {"sourceId", "publishedAt"} | ({"ownerUid"} if kind == "expert" else set())
        if require_presence:
            allowed |= {"visibility"}
        marker_keys = {"vector", "owner"} | ({"expert"} if kind == "expert" else set())
        for row in rows:
            if type(row) is not dict or row.keys() != allowed:
                raise Unavailable()
            if require_presence:
                markers = row["visibility"]
                if (type(markers) is not dict or markers.keys() != marker_keys
                        or any(type(flag) is not bool for flag in markers.values())):
                    raise Unavailable()
            source, moment = row["sourceId"], row["publishedAt"]
            pattern = VECTOR_ID if kind == "vector" else ID
            if type(source) is not str or not pattern.fullmatch(source) or (kind, source) in seen:
                raise Unavailable()
            seen.add((kind, source))
            if kind == "expert" and (type(row["ownerUid"]) is not str or not OWNER.fullmatch(row["ownerUid"])):
                raise Unavailable()
            key = timestamp(moment)
            if key > checkpoint:
                raise Unavailable()
            ident = token(kind, source, moment)
            projection = {"kind": kind, "publishedAt": moment}
            normalized.append((key, kind, ident, projection, {**row, **projection}))
    normalized.sort(key=lambda row: row[:3], reverse=True)
    window = normalized[:LIMIT]
    return {"schema": 1, "ids": [row[2] for row in window]}, {
        row[2]: row[3] for row in window
    }, {row[2]: row[4] for row in window}
