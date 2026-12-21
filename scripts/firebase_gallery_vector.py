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

# Geometry copied from Pointify's native PointerRenderer (100 × 100).
# ModernDex is adapted from AOSP pointer_arrow_vector.xml, Copyright 2024
# The Android Open Source Project, Apache License 2.0.
PATHS = {
    "Arrow": "M16 12 L16 78 34 61 48 90 61 83 47 55 83 54 Z",
    "ClassicArrow": "M18 10 L18 78 33 64 46 91 57 86 44 59 66 57 Z",
    "SlimArrow": "M20 11 L25 81 40 66 54 90 63 84 49 60 72 55 Z",
    "LinkHand": "M47 10 Q54 10 54 18 L54 42 Q63 37 67 46 Q75 43 79 53 Q87 53 87 63 Q87 78 76 90 L48 90 Q35 76 23 61 Q20 54 27 52 Q32 50 40 60 L40 18 Q40 10 47 10 Z",
    "TextBeam": "M30 17 L70 17 70 25 54 25 54 75 70 75 70 83 30 83 30 75 46 75 46 25 30 25 Z",
    "Dot": "M20 50 A30 30 0 1 0 80 50 A30 30 0 1 0 20 50 Z",
    "Ring": "M17 50 A33 33 0 1 0 83 50 A33 33 0 1 0 17 50 Z M30 50 A20 20 0 1 0 70 50 A20 20 0 1 0 30 50 Z",
    "Diamond": "M50 12 L88 50 50 88 12 50 Z",
    "Triangle": "M50 12 L88 85 12 85 Z",
    "Cross": "M42 12 L58 12 58 42 88 42 88 58 58 58 58 88 42 88 42 58 12 58 12 42 42 42 Z",
    "ModernDex": ("M16.34 11.18 6.77 4.02a1.78 1.78 0 0 0-1.88-.17"
                  "c-.63.31-1 .91-1 1.6l.01 11.96c0 .9.6 1.46 1.15 1.67"
                  "a1.74 1.74 0 0 0 1.98-.45l2.96-3.19c.3-.32.7-.52 1.13-.56"
                  "l4.33-.47a1.8 1.8 0 0 0 .89-3.23z"),
}

def vector_svg(profile_bytes):
    """Only fixed artwork and numbers validated by vector_profile reach SVG."""
    d = json.loads(profile_bytes)
    shape = d["shape"]
    transform = ""
    width = min(d["stroke"] / d["size"] * 100, 16)
    if shape == "ModernDex":
        # Native scales the 24-unit path to 100 before painting its centered outline.
        # CairoSVG 2.8.2 scales the painted stroke with the path and ignores vector-effect.
        # Express the already-normalized width back in path units before Cairo paints.
        scale = 100 / 24
        transform = f' transform="scale({scale:.12g})"'
        width /= scale
    opacity = int(d["opacity"] * 255 + .5) / 255
    fill, outline = f'#{d["fill"] & 0xffffff:06x}', f'#{d["outline"] & 0xffffff:06x}'
    # Match Android's separate fill/stroke passes (not group opacity).
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" width="100" height="100" viewBox="0 0 100 100">'
        f'<path d="{PATHS[shape]}"{transform} fill="{fill}" fill-rule="evenodd" '
        f'fill-opacity="{opacity:.8g}" stroke="{outline}" stroke-opacity="{opacity:.8g}" '
        f'stroke-width="{width:.8g}" stroke-linejoin="round" stroke-linecap="round"/></svg>'
    ).encode("ascii")
