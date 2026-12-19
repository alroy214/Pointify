"""Pure planner for the separate Pointify Preview public Expert Images inventory."""
from hashlib import sha256
import re

from firebase_gallery_catalog import Unavailable, timestamp

PAGE = 25
PREVIEW_MAX = 250
ID = re.compile(r"[a-f0-9]{64}")


def _clock(value):
    try:
        return timestamp(value)
    except (TypeError, ValueError, AttributeError):
        raise Unavailable() from None


def _opaque(context):
    return sha256(("pointify-preview-images-v1\n" + context).encode("ascii")).hexdigest()


def plan_expert_images(rows, *, cutoff, complete, ready_ids):
    """Accept an independently attested full current source or refuse to replace the view.

    `ready_ids` must attest exact Experts whose canonical bytes and private
    binding are already staged under the existing scoped Rules contract.
    Incomplete, unsupported, or overbound source input has no output.
    """
    if (complete is not True or type(rows) is not list or len(rows) > PREVIEW_MAX
            or type(ready_ids) is not frozenset):
        raise Unavailable()
    now = _clock(cutoff)
    checked, seen = [], set()
    for row in rows:
        if type(row) is not dict or set(row) != {"id", "publishedAt"}:
            raise Unavailable()
        ident = row["id"]
        if (type(ident) is not str or not ID.fullmatch(ident) or ident in seen or ident not in ready_ids):
            raise Unavailable()
        at = _clock(row["publishedAt"])
        if at > now:
            raise Unavailable()
        seen.add(ident)
        checked.append((at, ident))
    checked.sort(reverse=True)
    ids = [ident for _, ident in checked]
    generation = _opaque("generation\n" + "\n".join(ids))
    slugs = ["latest"] + [
        _opaque(generation + "\npage\n" + str(start // PAGE)) for start in range(PAGE, len(ids), PAGE)
    ]
    documents = {}
    for number, slug in enumerate(slugs):
        documents[slug] = {
            "schema": 1,
            "ids": ids[number * PAGE:(number + 1) * PAGE],
            "next": slugs[number + 1] if number + 1 < len(slugs) else None,
        }
    return documents
