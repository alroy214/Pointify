"""Offline, default-off preparation for one trusted Regular first publication.

A future server callback supplies fresh authoritative snapshot evidence. This
module does not look up documents, accept client receipts, assign commit
versions, mutate a current pointer, or perform any writes.
"""
from copy import deepcopy
from dataclasses import dataclass, field
from hashlib import sha256
from io import BytesIO
import json

from PIL import Image

from expert_media_ingest import MAX_BYTES, PNG, Reject
from firebase_gallery_vector import Unavailable, vector_profile
from regular_final_contract import (
    RegularFinalSnapshot, SCHEMA, Versioned, _hex, _verified_media, _version,
    select_saved_regular_png,
)


@dataclass(frozen=True)
class TrustedRegularWork:
    # Assigned by the trusted finalizer, never copied from a client receipt.
    operation: str
    publication_key: str
    incarnation: str
    auth_generation: int


@dataclass(frozen=True)
class ReadEvidence:
    work: TrustedRegularWork
    source: Versioned
    owner_visible: bool
    erasure_clear: bool
    final: Versioned | None = None
    pointer: Versioned | None = None
    sidecar: Versioned | None = None


@dataclass(frozen=True)
class Candidate:
    work: TrustedRegularWork
    source_version: str
    vector_digest: str
    png: bytes
    png_digest: str
    pixel_digest: str


@dataclass(frozen=True)
class FirstCreate:
    # Storage adapter must commit these three together, all with exists=False.
    # These are proposed field maps only. This object is not a ready observation.
    final: dict
    pointer: dict
    sidecar: dict
    exists: bool = field(default=False, init=False)


def _source(evidence, enabled):
    if (enabled is not True or type(evidence) is not ReadEvidence
            or type(evidence.work) is not TrustedRegularWork
            or type(evidence.source) is not Versioned or not _version(evidence.source.version)
            or evidence.owner_visible is not True or evidence.erasure_clear is not True):
        raise Unavailable()
    work = evidence.work
    if (not all(_hex(v) for v in (work.operation, work.publication_key, work.incarnation))
            or type(work.auth_generation) is not int or work.auth_generation <= 0):
        raise Unavailable()
    vector = vector_profile(evidence.source.fields, owner_visible=True)
    canonical = json.dumps(json.loads(vector), sort_keys=True, separators=(",", ":"), allow_nan=False)
    return sha256(canonical.encode("utf-8")).hexdigest()


def _digests(png):
    if type(png) is not bytes or not 1 <= len(png) <= MAX_BYTES:
        raise Unavailable()
    try:
        with Image.open(BytesIO(png), formats=("PNG",)) as img:
            if img.size != (100, 100) or img.n_frames != 1:
                raise Unavailable()
            rgba = img.convert("RGBA").tobytes()
    except (Reject, OSError):
        raise Unavailable() from None
    encoded, pixels = sha256(png).hexdigest(), sha256(rgba).hexdigest()
    _verified_media(png, encoded, pixels)
    return encoded, pixels


def render_candidate(initial, *, render_png, enabled=False):
    """Invoke only outside Firestore transaction; render_png uses #411's normalized PNG adapter."""
    digest = _source(initial, enabled)
    png = render_png(deepcopy(initial.source.fields), trusted_revision=initial.work.incarnation)
    encoded, pixels = _digests(png)
    return Candidate(initial.work, initial.source.version, digest, png, encoded, pixels)


def prepare_first_create(candidate, current, *, enabled=False):
    """Call with fresh reads belonging to the actual future commit transaction.

    Compare all source fences to the rendered snapshot before preparing writes.
    Nothing can be staged if the live state changed, even with identical pixels.
    """
    digest = _source(current, enabled)
    if (type(candidate) is not Candidate or candidate.work != current.work
            or candidate.source_version != current.source.version or candidate.vector_digest != digest
            or _digests(candidate.png) != (candidate.png_digest, candidate.pixel_digest)):
        raise Unavailable()
    work = current.work
    shared = {"schema": SCHEMA, "operationId": work.operation,
              "publicationKey": work.publication_key, "incarnation": work.incarnation}
    media = {"pngSha256": candidate.png_digest, "pixelSha256": candidate.pixel_digest}
    first = FirstCreate(
        shared | media | {"state": "ready", "action": "publish",
                          "authGeneration": work.auth_generation, "sourceVersion": candidate.source_version,
                          "vectorSha256": candidate.vector_digest},
        shared,
        shared | media | {"mime": PNG, "png": candidate.png},
    )
    group = (current.final, current.pointer, current.sidecar)
    if all(row is None for row in group):
        return first
    if not all(type(row) is Versioned for row in group):
        raise Unavailable()
    if tuple(row.fields for row in group) != (first.final, first.pointer, first.sidecar):
        raise Unavailable()
    verified = RegularFinalSnapshot(
        current.source, work.publication_key, work.incarnation, work.auth_generation,
        current.owner_visible, current.erasure_clear, *group,
    )
    select_saved_regular_png(verified, expected_operation=work.operation, enabled=True)
    return None
