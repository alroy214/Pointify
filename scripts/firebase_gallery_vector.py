"""Strict portable Vector validation for the direct Firebase gallery."""
import json
import math

SHAPES = {
    "Arrow", "ClassicArrow", "SlimArrow", "LinkHand", "TextBeam", "Dot",
    "Diamond", "Ring", "Cross", "Triangle", "ModernDex",
}
BOUNDS = {"size": (16, 64), "stroke": (0, 4), "opacity": (0.1, 1),
          "x": (0, 0.9900000095367432), "y": (0, 0.9900000095367432)}
KEYS = set(BOUNDS) | {"shape", "fill", "outline"}

class Unavailable(Exception):
    """Missing, ineligible or invalid data; do not serve an artifact."""

def vector_profile(record, *, owner_visible):
    # The gateway must determine owner_visible in the same Firestore snapshot.
    if (type(record) is not dict or owner_visible is not True
            or record.get("status") != "published"
            or type(record.get("version")) is not int or record["version"] != 1
            or record.get("hasImage") is not False):
        raise Unavailable()
    pointer = record.get("pointer")
    if type(pointer) is not dict or pointer.keys() != KEYS:
        raise Unavailable()
    if type(pointer["shape"]) is not str or pointer["shape"] not in SHAPES:
        raise Unavailable()
    for key in ("fill", "outline"):
        if type(pointer[key]) is not int or not -16777216 <= pointer[key] <= -1:
            raise Unavailable()
    for key, (lower, upper) in BOUNDS.items():
        value = pointer[key]
        if (type(value) not in (int, float) or not lower <= value <= upper
                or not math.isfinite(value)):
            raise Unavailable()
    profile = {"format": "pointify-profile", "version": 1,
               "name": "Community cursor", **pointer, "image": None}
    return json.dumps(profile, separators=(",", ":"), allow_nan=False).encode("utf-8")
