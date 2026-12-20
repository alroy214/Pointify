"""Trusted read-only check before using a ready gallery operation as a wake."""
from datetime import datetime, timedelta, timezone
from hashlib import sha256
import re

from firebase_gallery_attribution import UID, is_match
from firebase_gallery_catalog import ID, Unavailable, timestamp
from firestore_server import Timestamp, native_erasure_operation_path

PROJECT = "pointify-community-preview"
PREFIX = f"projects/{PROJECT}/databases/(default)/documents"
REVISION = re.compile(r"[1-9][0-9]{0,15}")
ONLY = {"schema", "operationId", "generation", "readyRevision", "action", "ownerUid",
        "authGeneration", "publicationId", "digest"}


def _one(doc):
    if doc is None:
        raise Unavailable()
    return doc.fields


def _valid_ready(db, tx, operation, *, observed_version=None):
    receipt, authority = db.read(tx, ("communityGalleryOperations", operation),
                                 ("communityGalleryOperationAuthority", operation), require_complete=True)
    proof, ready = _one(authority), _one(receipt)
    uid, generation, public, digest, action = (proof.get(k) for k in (
        "ownerUid", "authGeneration", "publicationId", "digest", "action"
    ))
    opaque, revision = proof.get("generation"), proof.get("readyRevision")
    if (set(proof) != ONLY or type(proof["schema"]) is not int or proof["schema"] != 1
            or proof["operationId"] != operation or not is_match(opaque, ID) or not is_match(revision, REVISION)
            or not is_match(uid, UID) or type(generation) is not int or generation <= 0
            or not is_match(public, ID) or not is_match(digest, ID)
            or action not in ("publish", "hide", "restore")):
        raise Unavailable()
    pointer_shape = {"schema": 1, "operationId": operation, "generation": opaque, "readyRevision": revision}
    if type(ready.get("schema")) is not int or ready != pointer_shape | {"action": action, "state": "ready"}:
        raise Unavailable()
    parent, key = native_erasure_operation_path(uid)
    owner_key = sha256(uid.encode("ascii")).hexdigest()
    pointer, current, *others = db.read(
        tx, ("communityGalleryMutationCurrent", public), ("communityAccountErasureAccountGenerations", uid),
        (parent, key), (parent, key.upper()),
        ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper()),
        ("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid),
        ("communityAccountVisibility", owner_key),
        ("config", "community"), ("config", "expertRecipeQueue"),
        require_complete=True,
    )
    current_gen = _one(current).get("createdAtMs")
    current_pointer = _one(pointer)
    if (type(current_pointer.get("schema")) is not int or current_pointer != pointer_shape
            or type(current_gen) is not int or current_gen != generation
            or any(row is not None for row in others[:4])
            or any(row is not None and row.fields.get("state") != "visible" for row in others[4:7])
            or _one(others[7]).get("enabled") is not True or _one(others[7]).get("publicReadEnabled") is not True
            or _one(others[8]).get("enabled") is not True):
        raise Unavailable()
    canonical, = db.read(tx, ("expertV2PublicMedia", public), require_complete=True,
                         mask=["ownerKey", "sha256", "mime", "status", "publicationVisibility", "publishedAt"])
    data = _one(canonical)
    at = data.get("publishedAt")
    earliest = datetime(1970, 1, 1, tzinfo=timezone.utc) + timedelta(milliseconds=generation)
    if (data.get("ownerKey") != owner_key or data.get("sha256") != digest or data.get("status") != "published"
            or data.get("mime") not in ("image/png", "image/gif") or type(at) is not Timestamp
            or timestamp(at.value) < timestamp(earliest.isoformat().replace("+00:00", "Z"))
            or data.get("publicationVisibility", "visible") != ("hidden" if action == "hide" else "visible")
            or not isinstance(canonical.version, str) or not canonical.version
            or canonical.version != authority.version or canonical.version != pointer.version
            or canonical.version != receipt.version):
        raise Unavailable()
    if observed_version is not None:
        observed_version(canonical.version)
    return action, public


def authorize_current_ready_operation(db, *, opaque_operation):
    """Use current Preview read-only WIF; no mutation, returned source identity or data."""
    if db.prefix != PREFIX or not is_match(opaque_operation, ID):
        raise Unavailable()

    def read(tx):
        if not tx:
            raise Unavailable()
        _valid_ready(db, tx, opaque_operation)
        return True, []

    return db.transact(read, read_only=True)
