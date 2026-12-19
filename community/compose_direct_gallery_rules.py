#!/usr/bin/env python3
"""Compose only the Preview gallery fragment; never deploy rules."""
import argparse
from hashlib import sha256
from pathlib import Path
import re
from textwrap import indent

SCOPE = re.compile(rb"^  match /databases/\{database\}/documents \{(\r?\n)", re.MULTILINE)
FRAGMENT = Path(__file__).parent / "firebase-preview/direct-gallery.rules.inc"


def compose(raw, expected_sha, fragment=None):
    if not re.fullmatch(r"[a-f0-9]{64}", expected_sha) or sha256(raw).hexdigest() != expected_sha:
        raise ValueError("Preview baseline differs; compare the exact reviewed rules")
    positions = list(SCOPE.finditer(raw))
    if len(positions) != 1 or b"communityGalleryCandidates" in raw or b"galleryLive()" in raw:
        raise ValueError("Expected one unmodified documents scope")
    for helper in (b"publicCatalog", b"ownerVectorVisibilityPath",
                   b"nativeErasureKey", b"nativeErasureOperationPath"):
        if len(re.findall(rb"\bfunction " + helper + rb"\(", raw)) != 1:
            raise ValueError("Missing canonical Preview helper")
    mark = positions[0]
    eol = mark.group(1)
    addition = indent(FRAGMENT.read_text(encoding="utf-8") if fragment is None else fragment, "    ")
    return raw[:mark.end()] + eol.join(addition.rstrip().encode().splitlines()) + eol + eol + raw[mark.end():]


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("baseline", type=Path)
    cli.add_argument("reviewed_baseline_sha256")
    cli.add_argument("output", type=Path)
    args = cli.parse_args()
    result = compose(args.baseline.read_bytes(), args.reviewed_baseline_sha256)
    with args.output.open("xb") as out:
        out.write(result)
