"""Inert v2 proof extension for the existing protected library bundle.

Not wired to a route or writer. A digest by itself is not authority: a future
receiver must derive every row from the exact #819 current owner/enrollment,
visibility and source/version transaction, then include this commitment in
its authenticated manifest. A writer must compare a freshly recomputed
commitment immediately before staging, never accept caller selectors.
"""
import hashlib
import json
import re

from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_projection import token
from render_creator_github_files import _alias, _name

HEX = re.compile(r"[a-f0-9]{64}")
PROOF_KEYS = frozenset({"publicationId", "stem", "sha256", "profileSha256", "publishedAt",
                        "alias", "name", "generation", "sourceFence"})


def _need(ok):
    if not ok:
        raise Unavailable()


def _hex(value):
    return type(value) is str and HEX.fullmatch(value) is not None


def _stem(publication, published, png, profile):
    opaque = (hashlib.sha256(("pointify-undated-expert-v1\n" + publication).encode("ascii")).hexdigest()
              if published is None else token("expert", publication, published))
    return "cursor-" + hashlib.sha256((opaque + png + profile).encode("ascii")).hexdigest()


def expert_proof_commitment(expert, proof):
    """Canonical binding to precisely the complete authenticated Expert rows.

    Input proof must be produced by the trusted authenticated receiver, not a
    client. The v1 catalog provides exact row digests but no owner authority.
    Absence of a v2 proof must never cause adoption of a historical creator.
    """
    _need(type(expert) is dict and set(expert) == {"revision", "complete", "rows"}
          and expert["complete"] is True and _hex(expert["revision"])
          and type(expert["rows"]) is list and len(expert["rows"]) <= 200
          and type(proof) is list and len(proof) == len(expert["rows"]))
    entries = {}
    for entry in expert["rows"]:
        _need(type(entry) is dict and set(entry) == {"row", "pngDigest", "profileDigest"}
              and _hex(entry["pngDigest"]) and _hex(entry["profileDigest"]))
        row = entry["row"]
        _need(type(row) is dict and set(row) == {"kind", "stem", "publishedAt", "caption"}
              and row["kind"] == "expert" and type(row["stem"]) is str and re.fullmatch(r"cursor-[a-f0-9]{64}", row["stem"])
              and row["stem"] not in entries)
        entries[row["stem"]] = entry
    by_stem, publications = {}, set()
    for owner in proof:
        _need(type(owner) is dict and set(owner) == PROOF_KEYS
              and all(_hex(owner[key]) for key in ("publicationId", "sha256", "profileSha256", "sourceFence"))
              and type(owner["generation"]) is int and owner["generation"] > 0
              and owner["publicationId"] not in publications and owner["stem"] in entries
              and owner["stem"] not in by_stem)
        _alias(owner["alias"])
        _name(owner["name"])
        at = owner["publishedAt"]
        if at is not None:
            timestamp(at)
        entry = entries[owner["stem"]]
        _need(at == entry["row"]["publishedAt"] and owner["sha256"] == entry["pngDigest"]
              and owner["profileSha256"] == entry["profileDigest"]
              and owner["stem"] == _stem(owner["publicationId"], at, owner["sha256"], owner["profileSha256"]))
        publications.add(owner["publicationId"])
        by_stem[owner["stem"]] = owner
    _need(set(by_stem) == set(entries))
    canonical = json.dumps({"schema": 2, "revision": expert["revision"],
                            "expert": [by_stem[key] for key in sorted(by_stem)]},
                           ensure_ascii=True, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(("pointify-expert-library-proof-v2\n" + canonical).encode("ascii")).hexdigest()


def verify_fresh_expert_proof(expert, proof, committed, fresh_expert, fresh_proof, fresh_committed):
    """Compare independent authenticated captures; no fallback to v1 or names."""
    _need(_hex(committed) and committed == fresh_committed
          and expert_proof_commitment(expert, proof) == committed
          and expert_proof_commitment(fresh_expert, fresh_proof) == committed
          and expert == fresh_expert)
    return {row["stem"]: dict(row) for row in proof}
