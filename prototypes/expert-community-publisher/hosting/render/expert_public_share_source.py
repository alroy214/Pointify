"""Exact Expert source proof and readback orchestration; not mounted.

Uses the existing bounded catalog read scope. No account IDs, private fields,
write, full catalog scan, public rendering or link fallback are returned.
"""
from hashlib import sha256

from expert_public_share_projection import (
    MAX_FILE_BYTES, SourceWitness, _bytes, _hex, _require, _source_stem,
    resolve_share_link, verify_writer_receipt,
)
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_projection import token
from firebase_gallery_vector import Unavailable as InvalidAsset
from firebase_library_exact_top import _exact_expert
from firebase_library_source_snapshot import COLLECTIONS, PREFIX, PrivateCatalogRow, _transaction
from firebase_library_visibility_review import _current_public_row
from firestore_server import FirestoreError, Timestamp, decode_fields

COLLECTION = "expertV2PublicMedia"
FIELDS = COLLECTIONS[COLLECTION][1]


def _read_catalog_row(db, tx, publication_id):
    """Use the existing exact batchGet mask, retaining createTime for owner fence.

    Firestore.read() omits createTime. A raw exact batchGet under the identical
    existing read-only allowlist preserves the required trusted incarnation.
    """
    _require(db.prefix == PREFIX and db.catalog_snapshot is True and _transaction(tx))
    name = db.path((COLLECTION, publication_id))
    _require(name == f"{PREFIX}/{COLLECTION}/{publication_id}")
    result = db.request("POST", ":batchGet", {"documents": [name], "transaction": tx,
                                             "mask": {"fieldPaths": list(FIELDS)}})
    _require(type(result) is list and len(result) == 1 and type(result[0]) is dict
             and set(result[0]) == {"found", "readTime"})
    timestamp(result[0]["readTime"])
    doc = result[0]["found"]
    _require(type(doc) is dict and set(doc) == {"name", "createTime", "updateTime", "fields"}
             and doc["name"] == name and type(doc["fields"]) is dict
             and set(doc["fields"]) <= set(FIELDS)
             and all(type(value) is dict and len(value) == 1 for value in doc["fields"].values()))
    created, version = timestamp(doc["createTime"]), timestamp(doc["updateTime"])
    _require(created <= version)
    fields = decode_fields(doc["fields"])
    _require(fields.get("status") == "published"
             and fields.get("publicationVisibility", "visible") == "visible"
             and fields.get("mime") == "image/png")
    date = fields.get("publishedAt")
    _require("publishedAt" not in fields or (type(date) is Timestamp
             and created <= timestamp(date.value) <= version))
    return PrivateCatalogRow(name, doc["updateTime"], doc["createTime"],
                             date.value if date is not None else None, fields)


def _prove_source(db, tx, publication_id, digest, guest_before):
    community, gallery = db.read(tx, ("config", "community"), ("config", "communityGallery"),
                                 mask=["enabled", "publicReadEnabled"], require_complete=True)
    _require(community is not None and gallery is not None
             and community.fields.get("enabled") is True
             and community.fields.get("publicReadEnabled") is True
             and gallery.fields.get("enabled") is True)
    source = _read_catalog_row(db, tx, publication_id)
    # Strict trusted job/owner proof only. Do not pass the historical owner
    # fallback maps from the broad library refresh or infer an owner from title.
    _require(_current_public_row(db, tx, COLLECTION, source, {}, exact_expert_media_later=True))
    if source.published_at is None:
        opaque = sha256(("pointify-undated-expert-v1\n" + publication_id).encode("ascii")).hexdigest()
        published = None
    else:
        seconds, fraction = timestamp(source.published_at)
        published = f"{seconds}.{fraction}Z"
        opaque = token("expert", publication_id, published)
    # The exact writer checks the same masked row/version again in this
    # transaction, and uses its existing validated PNG/profile serializer.
    item = _exact_expert(db, tx, source, publication_id, opaque, published)
    _require(item.png_sha256 == digest and item.png == guest_before)
    witness = SourceWitness(publication_id, digest, source.version, source.published_at,
                            True, item.png, item.profile, guest_before)
    _require(_source_stem(witness)[0] == item.stem)
    return witness


def read_current_expert_source(db_factory, guest_read, publication_id, digest, *, enabled=False):
    """One exact source, read-only, bracketed with the installed anonymous guest read.

    db_factory must provide the existing Preview catalog_snapshot transport with
    a finite deadline. guest_read must be the existing bounded installed guest
    client, never an arbitrary URL or private Firebase path from the caller.
    """
    if enabled is not True:
        return None
    try:
        _require(_hex(publication_id) and _hex(digest) and callable(db_factory) and callable(guest_read))
        before = guest_read(publication_id)
        _require(_bytes(before, MAX_FILE_BYTES) and sha256(before).hexdigest() == digest)
        db = db_factory()
        _require(db.prefix == PREFIX and db.catalog_snapshot is True and db.read_deadline is not None)
        witness = db.transact(lambda tx: (_prove_source(db, tx, publication_id, digest, before), []),
                              read_only=True)
        after = guest_read(publication_id)
        _require(_bytes(after, MAX_FILE_BYTES) and after == before)
        return witness
    except (Unavailable, InvalidAsset, FirestoreError, AttributeError, KeyError, TypeError, ValueError,
            OverflowError, OSError):
        return None


def prove_current_share_link(publication_id, digest, read_source, read_public, *, enabled=False,
                             expected_key=None):
    """Compose already trusted readers; repeat exact source proof after public readback.

    read_public receives the exact current SourceWitness and must return
    (ReleaseReadback or ReleaseMetadataReadback, exact_writer_row, exact_rendered_detail)
    from a verified current Main snapshot and fixed release, using existing read
    scope. The expected detail must be independently rendered, not copied from the
    observed page. A future GET responder must pass the exact receipt key and
    use no-store; no writes, redirects, or route mounting in this module.
    """
    if enabled is not True:
        return None
    try:
        _require(_hex(publication_id) and _hex(digest) and callable(read_source) and callable(read_public)
                 and (expected_key is None or _hex(expected_key)))
        before = read_source(publication_id, digest)
        _require(type(before) is SourceWitness and before.publication_id == publication_id
                 and before.digest == digest)
        _source_stem(before)
        proof = read_public(before)
        _require(type(proof) is tuple and len(proof) == 3)
        observed, writer_row, rendered = proof
        receipt = verify_writer_receipt(before, observed, exact_writer_row=writer_row,
                                        exact_rendered_detail=rendered)
        after = read_source(publication_id, digest)
        _require(type(after) is SourceWitness and after == before)
        return resolve_share_link(publication_id, digest, after, observed, (receipt,),
                                  enabled=True, expected_key=expected_key)
    except (Unavailable, InvalidAsset, FirestoreError, AttributeError, KeyError, TypeError, ValueError,
            OverflowError, OSError):
        return None
