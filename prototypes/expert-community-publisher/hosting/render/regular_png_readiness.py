"""Opt-in Render startup probe, not a renderer, feature flag, or installer.

See https://cairosvg.org/documentation/ for the native Cairo prerequisite.
The staged build does not assume that Render supplies Cairo. Qualification
requires reviewed packages and the exact expected loaded libcairo file digest.
"""
from hashlib import file_digest, sha256
from importlib.metadata import version
import os
from pathlib import Path
import re
import sys

HEX = re.compile(r"^[a-f0-9]{64}$")
CAIRO_FILE = re.compile(r"^libcairo\.so\.2(?:\.[0-9]+)*$")
PACKAGE_VERSIONS = {"CairoSVG": "2.8.2", "cairocffi": "1.7.1", "Pillow": "13.0.0"}
NATIVE_VERSION = "1.18.4"
GOLDEN = "c6d9d78803f825bc2d1ce020c74661bffefd63f040576ea3e6d8bd55411330b1"


def _loaded_cairo():
    libraries = set()
    for row in Path("/proc/self/maps").read_text(encoding="utf-8").splitlines():
        values = row.split(maxsplit=5)
        if len(values) == 6:
            _, _, _, dev, inode, path = values
            file = Path(path)
            if file.is_absolute() and CAIRO_FILE.fullmatch(file.name):
                major, minor = (int(x, 16) for x in dev.split(":"))
                libraries.add((file, major, minor, int(inode)))
    if len(libraries) != 1:
        return None
    file, major, minor, inode = libraries.pop()
    with file.open("rb") as handle:
        stat = os.fstat(handle.fileno())
        if (os.major(stat.st_dev), os.minor(stat.st_dev), stat.st_ino) != (major, minor, inode):
            return None
        if not 0 < stat.st_size <= 16 * 1024 * 1024:
            return None
        return file_digest(handle, "sha256").hexdigest()


def _probe(expected_native_file, *, native_version=NATIVE_VERSION):
    if not expected_native_file or HEX.fullmatch(expected_native_file) is None:
        return False
    if any(version(name) != expected for name, expected in PACKAGE_VERSIONS.items()):
        return False
    from cairocffi import cairo_version_string
    from firebase_gallery_regular_png import materialize_cairo

    if cairo_version_string() != native_version or _loaded_cairo() != expected_native_file:
        return False
    vector = {"version": 1, "status": "published", "hasImage": False,
              "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216,
                          "size": 24, "stroke": 1, "opacity": .9, "x": .25, "y": .3}}
    golden = materialize_cairo(vector, trusted_revision="a" * 64, owner_visible=True, enabled=True)
    return golden.sha256 == GOLDEN and sha256(golden.png).hexdigest() == GOLDEN


def main():
    # A staged script's directory is intentionally the only added project import root.
    root = Path(__file__).resolve().parent
    sys.path.insert(0, str(root))
    bookworm = root / "regular-png-python"
    native = NATIVE_VERSION
    if bookworm.is_dir():
        sys.path.insert(0, str(bookworm))
        native = "1.16.0"
    try:
        pin = ((root / "regular-png-native-bookworm.sha256").read_text(encoding="ascii").strip()
               if bookworm.is_dir() else os.environ.get("POINTIFY_RENDER_REGULAR_PNG_CAIRO_SHA256"))
        return 0 if _probe(pin, native_version=native) else 1
    except Exception:
        # No paths, local dependency errors, or values are printed from this probe.
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
