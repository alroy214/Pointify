"""Bounded, no-credential renderer child, launched only from the gated Preview route."""
import json
import os
from pathlib import Path
import resource
import sys


def main():
    resource.setrlimit(resource.RLIMIT_CPU, (3, 4))
    resource.setrlimit(resource.RLIMIT_AS, (320 * 1024 * 1024, 320 * 1024 * 1024))
    root = Path(__file__).resolve().parent
    sys.path[:0] = [str(root / "regular-png-python"), str(root)]
    from regular_png_readiness import _probe
    from firebase_gallery_regular_png import materialize_cairo

    if not _probe(os.environ.get("CAIRO_PIN"), native_version="1.16.0"):
        return 1
    raw = sys.stdin.buffer.read(513)
    if not 1 <= len(raw) <= 512:
        return 1
    pointer = json.loads(raw)
    record = {"status": "published", "version": 1, "hasImage": False, "pointer": pointer}
    # Child gets no actual nonce; only the parent carries the trusted revision.
    preview = materialize_cairo(record, trusted_revision="0" * 64, owner_visible=True, enabled=True)
    sys.stdout.buffer.write(preview.png)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception:
        raise SystemExit(1) from None
