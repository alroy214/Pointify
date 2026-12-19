#!/usr/bin/env python3
"""Build the review-only Preview rules candidate from the exact saved baseline."""
import argparse
from hashlib import sha256
from pathlib import Path

BASELINE = "b02ba5ca8b4019d967a9604ae7d654e46f2ac331a93fe19605324f38981cea5e"
KEYS = "['ownerUid','slot','title','description','category','version','pointer','hasImage','status','rating','createdAt','updatedAt']"


def compose(raw):
    if sha256(raw).hexdigest() != BASELINE:
        raise ValueError("Preview baseline differs; review and rebase instead of overriding it")
    text = raw.decode()

    def replace_once(old, new):
        nonlocal text
        if text.count(old) != 1:
            raise ValueError("Rules shape changed")
        text = text.replace(old, new, 1)

    replace_once("    function validDesign(d, id) {\n      return exact(d, " + KEYS + ")", """    function vectorDesignKeys(d) {
      let required = """ + KEYS + """;
      return d.keys().hasAll(required) && d.keys().hasOnly(required.concat(['publishedAt']))
        && (!('publishedAt' in d) || (d.publishedAt is timestamp && d.status != 'draft'));
    }
    function vectorFirstPublicationTime(before, after) {
      return !('publishedAt' in before)
        && (('publishedAt' in after && after.publishedAt == request.time)
          || (!('publishedAt' in after)
            && get(/databases/$(database)/documents/config/community).data
              .get('requireVectorPublicationTimestamp', false) == false));
    }
    function validDesign(d, id) {
      return vectorDesignKeys(d)""")
    for side in ("before", "after"):
        replace_once(f"exact({side}, {KEYS})", f"vectorDesignKeys({side})")
    replace_once("""            && ownerVectorAllowsPublicAfter(resource.data.ownerUid)
            && request.resource.data.diff(resource.data).affectedKeys().hasOnly(['status','updatedAt'])
            && request.resource.data.hasImage == false""", """            && ownerVectorAllowsPublicAfter(resource.data.ownerUid)
            && vectorFirstPublicationTime(resource.data, request.resource.data)
            && request.resource.data.diff(resource.data).affectedKeys().hasOnly(['status','updatedAt','publishedAt'])
            && request.resource.data.hasImage == false""")
    return text


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    candidate = compose(args.baseline.read_bytes())
    with args.output.open("x", encoding="utf-8") as target:
        target.write(candidate)
