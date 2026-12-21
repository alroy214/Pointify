"""Offline-only, hash-pinned composition. Never downloads or deploys Rules."""
import argparse
from hashlib import sha256
from pathlib import Path

BASELINE_SHA = "f360c0ec1d9d5c9537856b956f484056e3b8fc0c504195904eb5c10c8a832ba9"
PRE_IMAGES_BASELINE_SHA = "caf85cd3a34736e2183e2ae43ac083f75c3aba4da40a31cfc2a52da81ba14a7f"
ANCHOR = b"  match /databases/{database}/documents {\n"
ROOT = Path(__file__).resolve().parent


def compose(baseline, fragment, *, baseline_sha=None):
    approved = (BASELINE_SHA, PRE_IMAGES_BASELINE_SHA) if baseline_sha is None else (baseline_sha,)
    if sha256(baseline).hexdigest() not in approved:
        raise ValueError("Starred Preview baseline changed; export and review the active revision")
    if baseline.count(ANCHOR) != 1 or any(
        term in baseline for term in (b"regularGalleryHeads", b"regularGalleryOperations")
    ):
        raise ValueError("Unexpected or already-composed Rules")
    offset = baseline.index(ANCHOR) + len(ANCHOR)
    insertion = b"\n" + fragment.rstrip(b"\n") + b"\n\n"
    composite = baseline[:offset] + insertion + baseline[offset:]
    if composite[:offset] + composite[offset + len(insertion):] != baseline:
        raise ValueError("Original baseline bytes not preserved")
    return composite


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("baseline", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    source = compose(args.baseline.read_bytes(), ROOT.joinpath("first-publication.rules.inc").read_bytes())
    with args.output.open("xb") as out:
        out.write(source)
    print("Composite SHA-256:", sha256(source).hexdigest())


if __name__ == "__main__":
    main()
