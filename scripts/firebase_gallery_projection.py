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


def _same_fields(actual, expected):
    # Python considers True == 1 and 1 == 1.0. Firestore Rules do not.
    if type(actual) is not type(expected):
        return False
    if type(expected) is dict:
        return (actual.keys() == expected.keys()
                and all(_same_fields(actual[key], value) for key, value in expected.items()))
    if type(expected) is list:
        return len(actual) == len(expected) and all(_same_fields(a, b) for a, b in zip(actual, expected))
    from firestore_server import Timestamp
    if type(expected) is Timestamp:
        return timestamp(actual.value) == timestamp(expected.value)
    return actual == expected


def write_preview_projection(db, read_verified_sources, *, cutoff, apply=False, include_stage=False):
    """Use a Firestore transaction; dry-run by default and never enable gallery reads.

    read_verified_sources(tx) must independently attest a bounded current source
    read for both categories. It returns (vectors, experts, completed_vector,
    completed_expert) without media or other private data. Do not wire a cached
    list, an unverified attribution fallback, or a publicly callable writer.
    """
    if db.prefix != "projects/pointify-community-preview/databases/(default)/documents":
        raise Unavailable()

    if include_stage and apply is not False:
        raise Unavailable()

    def update(tx):
        vector, expert, vector_complete, expert_complete = read_verified_sources(tx)
        manifest, metadata, private = plan(
            vector, expert, cutoff=cutoff, vector_complete=vector_complete,
            expert_complete=expert_complete, require_presence=apply is True,
        )
        index_path = ("communityGalleryCandidates", "latest")
        retained_paths = [path for ident in manifest["ids"] for path in (
            ("communityGalleryEntries", ident), ("communityGalleryBindings", ident),
        )] if apply is True else []
        if apply is True:
            previous, *rows = db.read(tx, index_path, *retained_paths, require_complete=True)
        else:
            previous, *rows = db.read(tx, index_path)
        current = dict(zip(retained_paths, rows))
        if previous is None:
            old = set()
        else:
            data = previous.fields
            if type(data.get("schema")) is not int or data["schema"] != 1 or type(data.get("ids")) is not list:
                raise Unavailable()
            identifiers = data["ids"]
            if len(identifiers) > LIMIT or any(type(i) is not str or not ID.fullmatch(i) for i in identifiers):
                raise Unavailable()
            old = set(identifiers)
            if len(old) != len(identifiers):
                raise Unavailable()
        retired = sorted(old - set(metadata))
        summary = {"candidates": len(metadata), "retired": len(retired), "applied": apply is True}
        if apply is not True:
            if include_stage:
                from firebase_gallery_sources import prove_selected_profile
                latest = []
                for ident in manifest["ids"][:3]:
                    prove_selected_profile(db, tx, private[ident])
                    latest.append({"id": ident, **metadata[ident], "packaged": True})
                summary["latest"] = latest
                summary["packagedCount"] = len(latest)
            return summary, []
        writes = []
        # Fixed collections only. Write the generation atomically with the index.
        for ident in manifest["ids"]:
            public_fields = dict(metadata[ident])
            binding = dict(private[ident])
            # Preserve Firestore timestamp types without serializing UID in public data.
            from firestore_server import Timestamp
            public_fields["publishedAt"] = Timestamp(public_fields["publishedAt"])
            binding["publishedAt"] = Timestamp(binding["publishedAt"])
            for collection, fields in (("communityGalleryEntries", public_fields),
                                       ("communityGalleryBindings", binding)):
                path = (collection, ident)
                row = current[path]
                if row is None or not _same_fields(row.fields, fields):
                    writes.append(db.write(path, fields))
        for ident in retired:
            for collection in ("communityGalleryEntries", "communityGalleryBindings"):
                writes.append({"delete": db.path((collection, ident))})
        if previous is None or not _same_fields(previous.fields, manifest):
            writes.append(db.write(index_path, manifest))
        summary["writes"] = len(writes)
        return summary, writes

    return db.transact(update, read_only=apply is not True)


def project_current_preview_gallery(db, *, cutoff, apply=False, include_stage=False):
    """Project the two canonical catalogs in one transaction; defaults to read-only."""
    from firebase_gallery_sources import read_verified_sources
    return write_preview_projection(
        db, lambda transaction: read_verified_sources(db, transaction, include_presence=apply is True),
        cutoff=cutoff, apply=apply, include_stage=include_stage,
    )
