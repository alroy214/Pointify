"""Build the bounded Firebase gallery projection from trusted, current read results.

A trusted updater supplies normalized candidates after reading and verifying the
two source catalogs. This module performs no I/O and never enables publication.
"""
from hashlib import sha256
import re
from unicodedata import category, normalize
from firebase_gallery_catalog import ID, TIME, Unavailable, timestamp

VECTOR_ID = re.compile(r"[A-Za-z0-9_-]{1,128}_(?:10|[1-9])")
OWNER = re.compile(r"[A-Za-z0-9_-]{1,128}")
LIMIT = 24

def token(kind, source_id, published_at):
    match = TIME.fullmatch(published_at)
    seconds, fraction = match.groups()
    canonical = f"{seconds}.{(fraction or '').ljust(9, '0')}Z"
    return sha256(f"pointify-direct-gallery-v1\n{kind}\n{source_id}\n{canonical}".encode("ascii")).hexdigest()

def plan(vector, expert, *, cutoff, vector_complete, expert_complete):
    """Return (only-opaque index, exact-GET metadata, private binding write sets)."""
    if vector_complete is not True or expert_complete is not True:
        raise Unavailable()
    if any(type(rows) is not list or len(rows) > LIMIT for rows in (vector, expert)):
        raise Unavailable()
    checkpoint = timestamp(cutoff)
    seen, normalized = set(), []
    for kind, rows in (("vector", vector), ("expert", expert)):
        allowed = {"sourceId", "publishedAt"} | ({"ownerUid"} if kind == "expert" else set())
        for row in rows:
            if type(row) is not dict or row.keys() != allowed:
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


def _existing_expert_credit(db, tx, opaque_id, binding):
    """Exact positive proof only, never a search, title migration, or ownership inference."""
    asset_path = ("communityGalleryExpertAssets", opaque_id)
    binding_path = ("communityGalleryExpertAssetBindings", opaque_id)
    source_path = ("expertV2PublicMedia", binding["sourceId"])
    asset, asset_binding, canonical = db.read(tx, asset_path, binding_path, source_path, require_complete=True)
    if asset is None or asset_binding is None or canonical is None:
        return None
    a, b, s = asset.fields, asset_binding.fields, canonical.fields
    title, creator, generation = (s.get("publicArtworkTitle"), s.get("publicCreatorHandle"),
                                  s.get("publicCreditGeneration"))
    if (type(title) is not str or not 1 <= len(title) <= 60 or title != title.strip()
            or normalize("NFC", title) != title or any(category(ch).startswith("C") for ch in title)
            or type(creator) is not str or re.fullmatch(r"@[a-z]{3,12}_[a-z]{3,12}_[0-9]{4}", creator) is None
            or type(generation) is not int or generation <= 0 or b.get("generation") != generation):
        return None
    digest = s.get("sha256")
    stamp = s.get("publishedAt")
    if (a.get("schema") != 1 or b.get("schema") != 1 or b.get("guestAssetReadEnabled") is not True
            or b.get("sourceId") != binding["sourceId"] or a.get("publicationId") != binding["sourceId"]
            or b.get("ownerUid") != binding["ownerUid"] or s.get("publishedAt") != b.get("publishedAt")
            or getattr(stamp, "value", None) != binding["publishedAt"]
            or s.get("ownerKey") != sha256(binding["ownerUid"].encode("ascii")).hexdigest()
            or s.get("status") != "published" or s.get("publicationVisibility", "visible") != "visible"
            or a.get("mime") != "image/png" or s.get("mime") != "image/png"
            or type(digest) is not str or ID.fullmatch(digest) is None or a.get("sha256") != digest
            or type(a.get("payload")) is not bytes or not 8 <= len(a["payload"]) <= 262_144
            or a["payload"] != s.get("payload") or sha256(a["payload"]).hexdigest() != digest
            or any(a.get(field) != s.get(field) for field in ("hotspotX", "hotspotY"))):
        return None
    credit = {"schema": 1, "publicationId": binding["sourceId"], "sha256": digest,
              "title": title, "creator": creator}
    description = s.get("publicArtworkDescription")
    if (type(description) is str and 1 <= len(description) <= 160 and description == description.strip()
            and normalize("NFC", description) == description and not any(category(ch).startswith("C")
                                                                     for ch in description)):
        credit.update(schema=2, description=description)
    return credit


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
            expert_complete=expert_complete,
        )
        index_path = ("communityGalleryCandidates", "latest")
        previous = db.read(tx, index_path)[0]
        if previous is None:
            old = set()
        else:
            data = previous.fields
            if data.get("schema") != 1 or type(data.get("ids")) is not list:
                raise Unavailable()
            identifiers = data["ids"]
            if len(identifiers) > LIMIT or any(type(i) is not str or not ID.fullmatch(i) for i in identifiers):
                raise Unavailable()
            old = set(identifiers)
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
        credits = {
            ident: _existing_expert_credit(db, tx, ident, private[ident])
            for ident in manifest["ids"] if private[ident]["kind"] == "expert"
        }
        writes = [
            db.write(("communityGalleryExpertCredits", ident), credit)
            for ident, credit in credits.items() if credit is not None
        ]
        # Fixed collections only. Write the generation atomically with the index.
        for ident in manifest["ids"]:
            public_fields = dict(metadata[ident])
            binding = dict(private[ident])
            # Preserve Firestore timestamp types without serializing UID in public data.
            from firestore_server import Timestamp
            public_fields["publishedAt"] = Timestamp(public_fields["publishedAt"])
            binding["publishedAt"] = Timestamp(binding["publishedAt"])
            writes.append(db.write(("communityGalleryEntries", ident), public_fields))
            writes.append(db.write(("communityGalleryBindings", ident), binding))
        for ident in retired:
            for collection in ("communityGalleryEntries", "communityGalleryBindings"):
                writes.append({"delete": db.path((collection, ident))})
        writes.append(db.write(index_path, manifest))
        return summary, writes

    return db.transact(update, read_only=apply is not True)


def project_current_preview_gallery(db, *, cutoff, apply=False, include_stage=False):
    """Project the two canonical catalogs in one transaction; defaults to read-only."""
    from firebase_gallery_sources import read_verified_sources
    return write_preview_projection(
        db, lambda transaction: read_verified_sources(db, transaction),
        cutoff=cutoff, apply=apply, include_stage=include_stage,
    )
