#!/usr/bin/env python3
"""Compose the Expert visibility companion on the exact current Preview rules export."""
from argparse import ArgumentParser
from pathlib import Path
import hashlib


ANCHOR = "    // Explicit client denials for trusted Preview host records; no IAM grant.\n"
VECTOR = "        && request.resource.data.state == 'hidden'\n        && allVectorSlotsSettled(uid, 'published');"
TRANSITION = "        && resource.data.state != request.resource.data.state\n        && (request.resource.data.state == 'hidden'"


def replace_one(body, old, new):
    if body.count(old) != 1:
        raise ValueError("Unexpected base rule shape; review the current export before composing.")
    return body.replace(old, new, 1)


def compose(body, fragment):
    if "function ownerExpertProjectionPath(" in body:
        raise ValueError("Expert visibility is already present.")
    body = replace_one(body, VECTOR, VECTOR.replace(
        "        && allVectorSlotsSettled",
        "        && ownerExpertProjectionAfter(uid, 'hidden')\n        && allVectorSlotsSettled",
    ))
    body = replace_one(body, TRANSITION, TRANSITION.replace(
        "        && (request.resource.data.state",
        "        && ownerExpertProjectionAfter(uid, request.resource.data.state)\n"
        "        && (request.resource.data.state",
    ))
    return replace_one(body, ANCHOR, fragment.rstrip() + "\n\n" + ANCHOR)


def main():
    args = ArgumentParser(description=__doc__)
    args.add_argument("current_preview_rules", type=Path)
    args.add_argument("output", type=Path)
    args.add_argument("--sha256", required=True, help="Independently verified SHA-256 of the current rules export.")
    flags = args.parse_args()
    baseline = flags.current_preview_rules.read_bytes()
    if hashlib.sha256(baseline).hexdigest() != flags.sha256:
        args.error("Rules export does not match the pinned current Preview hash.")
    fragment = Path(__file__).resolve().parents[1] / "community/firebase-preview/expert-owner-visibility.rules.inc"
    with flags.output.open("x", encoding="utf-8", newline="\n") as target:
        target.write(compose(baseline.decode("utf-8"), fragment.read_text()))


if __name__ == "__main__":
    main()
