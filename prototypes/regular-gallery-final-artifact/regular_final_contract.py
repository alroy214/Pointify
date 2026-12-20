"""Offline, Regular-only final-artifact contract. Not a Firestore authorizer.

The input must come from one trusted, complete read-only snapshot. The caller
must prove current owner/erasure/visibility and obtain incarnation from a
trusted finalization protocol, never a client receipt or updatedAt.
This prototype has no runtime imports from existing gallery/Expert paths.
"""
from dataclasses import dataclass
from hashlib import sha256
from hmac import compare_digest
from io import BytesIO
import json
import re

from PIL import Image

from expert_media_ingest import MAX_BYTES, PNG, Reject, _verify_actual
from firebase_gallery_vector import Unavailable, vector_profile

HEX = re.compile(r"^[a-f0-9]{64}$")
VERSION = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$")
SCHEMA = "pointify-regular-gallery-final-v1"


@dataclass(frozen=True)
class Versioned:
    fields: dict
    version: str


@dataclass(frozen=True)
class RegularFinalSnapshot:
    current_source: Versioned
    current_publication_key: str
    current_incarnation: str
    current_auth_generation: int
    current_owner_visible: bool
    current_erasure_clear: bool
    final: Versioned
    current_pointer: Versioned
    sidecar: Versioned


def _has(shape, expected):
    return type(shape) is dict and set(shape) == expected


def _hex(value):
    return type(value) is str and HEX.fullmatch(value) is not None


def _version(value):
    return type(value) is str and VERSION.fullmatch(value) is not None


def _verified_media(blob, encoded_digest, pixel_digest):
    if type(blob) is not bytes or not 1 <= len(blob) <= MAX_BYTES:
        raise Unavailable()
    if not compare_digest(sha256(blob).hexdigest(), encoded_digest):
        raise Unavailable()
    try:
        actual = _verify_actual(blob, PNG)
        if (actual.width, actual.height, actual.frame_delays_ms) != (100, 100, ()):
            raise Unavailable()
        with Image.open(BytesIO(blob), formats=("PNG",)) as img:
            rgba = img.convert("RGBA").tobytes()
    except (Reject, OSError):
        raise Unavailable() from None
    if not compare_digest(sha256(rgba).hexdigest(), pixel_digest):
        raise Unavailable()
    return blob


def select_saved_regular_png(snapshot, *, expected_operation, enabled=False):
    """Returns exact stored PNG bytes only; no writes, resizes, or metadata exports."""
    if enabled is not True or type(snapshot) is not RegularFinalSnapshot or not _hex(expected_operation):
        raise Unavailable()
    final, pointer, sidecar, source = (
        snapshot.final, snapshot.current_pointer, snapshot.sidecar, snapshot.current_source,
    )
    if type(source) is not Versioned or not _version(source.version):
        raise Unavailable()
    if snapshot.current_owner_visible is not True or snapshot.current_erasure_clear is not True:
        raise Unavailable()
    return verify_original_regular_png(
        final, pointer, sidecar,
        operation=expected_operation,
        publication_key=snapshot.current_publication_key,
        incarnation=snapshot.current_incarnation,
        generation=snapshot.current_auth_generation,
        original_version=source.version,
        current_profile=vector_profile(source.fields, owner_visible=True),
    )


def verify_original_regular_png(
    final, pointer, sidecar, *, operation, publication_key, incarnation, generation,
    original_version, current_profile,
):
    """Verify immutable artifact group against actual original version and current vector bytes."""
    if (not _hex(operation) or not _version(original_version)
            or any(type(row) is not Versioned or not _version(row.version) for row in (final, pointer, sidecar))):
        raise Unavailable()
    if not final.version == pointer.version == sidecar.version:
        raise Unavailable()
    shared = {"schema", "operationId", "publicationKey", "incarnation"}
    proof_keys = shared | {"state", "action", "authGeneration", "sourceVersion",
                           "vectorSha256", "pngSha256", "pixelSha256"}
    sidecar_keys = shared | {"mime", "png", "pngSha256", "pixelSha256"}
    proof, chosen, saved = final.fields, pointer.fields, sidecar.fields
    if (not _has(proof, proof_keys) or not _has(chosen, shared) or not _has(saved, sidecar_keys)
            or proof["schema"] != SCHEMA or proof["state"] != "ready" or proof["action"] != "publish"
            or proof["operationId"] != operation
            or not all(_hex(proof[field]) for field in (
                "publicationKey", "incarnation", "vectorSha256", "pngSha256", "pixelSha256",
            ))):
        raise Unavailable()
    if any(chosen[key] != proof[key] or saved[key] != proof[key] for key in shared):
        raise Unavailable()
    if (publication_key != proof["publicationKey"]
            or incarnation != proof["incarnation"]
            or type(generation) is not int
            or type(proof["authGeneration"]) is not int or proof["authGeneration"] <= 0
            or proof["authGeneration"] != generation
            or proof["sourceVersion"] != original_version
            or saved["mime"] != PNG
            or saved["pngSha256"] != proof["pngSha256"]
            or saved["pixelSha256"] != proof["pixelSha256"]):
        raise Unavailable()
    canonical = json.dumps(json.loads(current_profile), sort_keys=True, separators=(",", ":"), allow_nan=False)
    if not compare_digest(sha256(canonical.encode("utf-8")).hexdigest(), proof["vectorSha256"]):
        raise Unavailable()
    return _verified_media(saved["png"], proof["pngSha256"], proof["pixelSha256"])
