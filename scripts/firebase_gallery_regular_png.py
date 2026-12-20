"""Offline Regular gallery PNG contract. This module cannot authenticate, save or dispatch."""
from dataclasses import dataclass
from hashlib import sha256
from importlib import import_module
from io import BytesIO
import json
import re

from expert_media_ingest import MAX_BYTES, PNG, Reject, _verify_actual
from firebase_gallery_vector import Unavailable, vector_profile, vector_svg

REVISION = re.compile(r"[0-9a-f]{64}")
CAIROSVG_VERSION = "2.8.2"


@dataclass(frozen=True)
class Source:
    revision: str
    vector_digest: str


@dataclass(frozen=True)
class Preview:
    source: Source
    png: bytes
    sha256: str


def _snapshot(record, revision, owner_visible, enabled):
    # A trusted caller must prove this opaque publication revision independently
    # (owner/account generation + publication transition). No timestamp fallback.
    if enabled is not True or type(revision) is not str or not REVISION.fullmatch(revision):
        raise Unavailable()
    profile = vector_profile(record, owner_visible=owner_visible)
    canonical = json.dumps(json.loads(profile), sort_keys=True, separators=(",", ":"), allow_nan=False)
    return Source(revision, sha256(canonical.encode("utf-8")).hexdigest()), profile


def _check_png(png):
    if type(png) is not bytes or not 1 <= len(png) <= MAX_BYTES:
        raise Unavailable()
    try:
        actual = _verify_actual(png, PNG)
    except (Reject, OSError) as exc:
        raise Unavailable() from exc
    if (actual.width, actual.height, actual.frame_delays_ms) != (100, 100, ()):
        raise Unavailable()


def materialize(record, *, trusted_revision, owner_visible, render_png, enabled=False):
    """Render only fixed trusted geometry; the qualified rasterizer is injected."""
    source, profile = _snapshot(record, trusted_revision, owner_visible, enabled)
    png = render_png(vector_svg(profile))
    _check_png(png)
    return Preview(source, png, sha256(png).hexdigest())


def plan_create(candidate, *, current_record, trusted_revision, owner_visible, existing=None, enabled=False):
    """Call only with one fresh transactional snapshot, including existing sidecar.

    Return immutable create-only content, or None for an exact same-sidecar retry.
    Refuse stale revisions, hidden sources, digest drift, and any existing conflict.
    The caller must enforce a storage-level exists=false precondition separately.
    """
    source, _ = _snapshot(current_record, trusted_revision, owner_visible, enabled)
    if type(candidate) is not Preview or candidate.source != source:
        raise Unavailable()
    _check_png(candidate.png)
    if candidate.sha256 != sha256(candidate.png).hexdigest():
        raise Unavailable()
    if existing is None:
        return candidate
    if type(existing) is not Preview or existing != candidate:
        raise Unavailable()
    return None


def materialize_cairo(record, *, trusted_revision, owner_visible, enabled=False):
    """Optional adapter, with no import or work unless materialize accepts the recipe.

    The approved host must supply pinned CairoSVG and a verified native libcairo;
    a Python dependency alone cannot prove byte parity on another host.
    """
    def render_validated_svg(svg):
        try:
            backend = import_module("cairosvg")
            if backend.__version__ != CAIROSVG_VERSION:
                raise Unavailable("Regular gallery Cairo renderer unavailable")
            raw = backend.svg2png(bytestring=svg, output_width=100, output_height=100, unsafe=False)
            if type(raw) is not bytes or not 1 <= len(raw) <= MAX_BYTES:
                raise Unavailable()
            from PIL import Image

            with Image.open(BytesIO(raw), formats=("PNG",)) as decoded:
                if decoded.size != (100, 100) or decoded.n_frames != 1:
                    raise Unavailable()
                rgba = decoded.convert("RGBA").tobytes()
            # Cairo adds ancillary metadata. Re-encode unchanged pixels in a clean
            # container accepted by our existing strict PNG validator.
            result = BytesIO()
            Image.frombytes("RGBA", (100, 100), rgba).save(result, format="PNG", compress_level=9)
            return result.getvalue()
        except (ImportError, OSError, RuntimeError, ValueError, AttributeError):
            raise Unavailable("Regular gallery Cairo renderer unavailable") from None

    return materialize(
        record, trusted_revision=trusted_revision, owner_visible=owner_visible,
        render_png=render_validated_svg, enabled=enabled,
    )
