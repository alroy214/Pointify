"""In-memory Firebase gallery packaging; never authorizes or serves a URL."""
from base64 import b64encode
from hashlib import sha256
from hmac import compare_digest
import json
import re

from expert_media_ingest import MAX_BYTES, PNG, Reject, _verify_actual
from firebase_gallery_vector import Unavailable, vector_profile

DIGEST = re.compile(r"[a-f0-9]{64}")


def profile_artifact(kind, record, *, owner_visible):
    """Caller must have proved current owner and publication visibility in its transaction."""
    if owner_visible is not True or type(record) is not dict or record.get("status") != "published":
        raise Unavailable()
    if kind == "vector":
        return vector_profile(record, owner_visible=True)
    if kind != "expert":
        raise Unavailable()
    image = _expert_png(record)
    x, y = (record.get(key) for key in ("hotspotX", "hotspotY"))
    if not all(type(v) in (int, float) and 0 <= v <= .99 for v in (x, y)):
        raise Unavailable()
    return json.dumps({"format": "pointify-profile", "version": 1,
                       "name": "Community cursor", "shape": "Arrow",
                       "fill": -1, "outline": -16777216, "size": 28, "stroke": 1.5,
                       "opacity": 1, "x": x, "y": y, "image": b64encode(image).decode("ascii")},
                      separators=(",", ":"), allow_nan=False).encode("ascii")


def _expert_png(record):
    image, digest = (record.get(key) for key in ("payload", "sha256"))
    if (record.get("mime") != PNG or type(image) is not bytes or not 1 <= len(image) <= MAX_BYTES
            or type(digest) is not str or not DIGEST.fullmatch(digest)
            or not compare_digest(sha256(image).hexdigest(), digest)):
        raise Unavailable()
    try:
        _verify_actual(image, PNG)
    except Reject:
        raise Unavailable() from None
    return image
