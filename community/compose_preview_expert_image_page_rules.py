#!/usr/bin/env python3
"""Add only the exact Expert Images page fragment to reviewed active Preview Rules."""
import argparse
from hashlib import sha256
from pathlib import Path
import re
from textwrap import indent

SCOPE = re.compile(rb"^  match /databases/\{database\}/documents \{(\r?\n)", re.MULTILINE)
FRAGMENT = Path(__file__).parent / "firebase-preview/expert-image-pages.rules.inc"


def compose(raw, expected_sha):
    if not re.fullmatch(r"[a-f0-9]{64}", expected_sha) or sha256(raw).hexdigest() != expected_sha:
        raise ValueError("Preview baseline differs; use an independently reviewed active export")
    positions = list(SCOPE.finditer(raw))
    if (len(positions) != 1 or b"communityGalleryImagePages" in raw
            or b"/communityGalleryPrivateState/" in raw):
        raise ValueError("Expected one documents scope and no overlapping page or private-state matcher")
    if any(len(re.findall(rb"\bfunction " + helper + rb"\(", raw)) != 1
           for helper in (b"galleryLive", b"galleryExpertAssetId")):
        raise ValueError("Expected the active exact Preview gallery/asset rules")
    if b"match /communityGalleryExpertAssets/{id}" not in raw:
        raise ValueError("Expected the existing exact scoped expert asset matcher")
    mark = positions[0]
    eol = mark.group(1)
    fragment = indent(FRAGMENT.read_text(encoding="utf-8"), "    ").rstrip().encode()
    return raw[:mark.end()] + eol.join(fragment.splitlines()) + eol + eol + raw[mark.end():]


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("baseline", type=Path)
    cli.add_argument("reviewed_baseline_sha256")
    cli.add_argument("output", type=Path)
    args = cli.parse_args()
    result = compose(args.baseline.read_bytes(), args.reviewed_baseline_sha256)
    with args.output.open("xb") as out:
        out.write(result)


if __name__ == "__main__":
    main()
