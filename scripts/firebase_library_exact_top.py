"""Bounded internal top-three snapshot. No route, authorization, network publication or fallback."""
from dataclasses import dataclass
from hashlib import sha256
import json
import re
from time import monotonic

from firebase_gallery_artifacts import _expert_png, profile_artifact
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_projection import token
from firebase_gallery_vector import Unavailable as InvalidAsset
from firebase_library_source_snapshot import COLLECTIONS, PREFIX, SECONDS
from firebase_library_visibility_review import _review_visible_sources
from firestore_server import FirestoreError
from regular_firestore_contract import read_current_regular_catalog_assets

TOP = 3
MAX_FILE_BYTES = 2_000_000
STEM = re.compile(r"cursor-[a-f0-9]{64}")
HEX = re.compile(r"[a-f0-9]{64}")


@dataclass(frozen=True, repr=False)
class ExactPublicGalleryItem:
    kind: str
    stem: str
    caption: str
    published_at: str
    png: bytes
    profile: bytes
    png_sha256: str
    profile_sha256: str


@dataclass(frozen=True, repr=False)
class PrivateExactGallerySnapshot:
    """Internal only: source revisions must not be serialized into a public bundle."""
    items: tuple
    winner_revisions: tuple


def _public_proof(snapshot):
    if (type(snapshot) is not PrivateExactGallerySnapshot
            or type(snapshot.items) is not tuple or type(snapshot.winner_revisions) is not tuple
            or len(snapshot.items) != len(snapshot.winner_revisions) or len(snapshot.items) > TOP):
        raise Unavailable()
    rows = []
    stems = set()
    for item, revision in zip(snapshot.items, snapshot.winner_revisions):
        if (type(item) is not ExactPublicGalleryItem or type(item.stem) is not str
                or STEM.fullmatch(item.stem) is None or item.stem in stems
                or (item.kind, item.caption) not in (("vector", "Vector"), ("expert", "Expert"))
                or timestamp(revision) < timestamp(item.published_at)):
            raise Unavailable()
        _item(item.kind, item.stem, item.caption, item.published_at, item.png, item.profile,
              item.png_sha256, item.profile_sha256)
        stems.add(item.stem)
        rows.append([item.kind, item.stem, item.caption, item.published_at,
                     revision, item.png_sha256, item.profile_sha256])
    wire = json.dumps(rows, separators=(",", ":"), ensure_ascii=True).encode("ascii")
    return sha256(b"pointify-private-gallery-proof-v1\n" + wire).hexdigest()


def check_gallery_candidate(staged, read_fresh, *, applied_proof=None):
    """Pure decision; refresh must be the same authorized complete snapshot read.

    A matched proof is not publication authority or an atomic cross-service lock.
    Never invoke a writer or fall back to the staged bytes from this function.
    """
    try:
        if not callable(read_fresh) or (applied_proof is not None and (
                type(applied_proof) is not str or HEX.fullmatch(applied_proof) is None)):
            raise Unavailable()
        old = _public_proof(staged)
        fresh = read_fresh()
        now = _public_proof(fresh)
    except (Unavailable, FirestoreError, AttributeError, KeyError, OSError, OverflowError, TypeError, ValueError):
        return "preserve", None
    if old != now:
        return "rebuild", None
    if applied_proof == now:
        return "unchanged", now
    return "match_for_review", now


def _exact_expert(db, tx, source, ident, opaque, published):
    mask = list(COLLECTIONS["expertV2PublicMedia"][1])
    (current,) = db.read(
        tx, ("expertV2PublicMedia", ident), mask=[*mask, "payload", "sha256"], require_complete=True,
    )
    if (current is None or current.version != source.version
            or {key: current.fields[key] for key in mask if key in current.fields} != source.fields
            or current.fields.get("status") != "published"
            or current.fields.get("publicationVisibility", "visible") != "visible"):
        raise Unavailable()
    # Existing Expert portable serializer wraps the already saved PNG; no decode-to-render or resize.
    png = _expert_png(current.fields)
    profile = profile_artifact("expert", current.fields, owner_visible=True)
    png_hex, profile_hex = sha256(png).hexdigest(), sha256(profile).hexdigest()
    stem = "cursor-" + sha256((opaque + png_hex + profile_hex).encode("ascii")).hexdigest()
    return _item("expert", stem, "Expert", published, png, profile, png_hex, profile_hex)


def _item(kind, stem, caption, published, png, profile, png_hex, profile_hex):
    if (type(png) is not bytes or not 1 <= len(png) <= MAX_FILE_BYTES
            or type(profile) is not bytes or not 1 <= len(profile) <= MAX_FILE_BYTES
            or sha256(png).hexdigest() != png_hex or sha256(profile).hexdigest() != profile_hex):
        raise Unavailable()
    return ExactPublicGalleryItem(kind, stem, caption, published, png, profile, png_hex, profile_hex)


def review_exact_public_top_three(db, *, cutoff, enabled=False, clock=monotonic):
    return review_exact_public_top_three_snapshot(db, cutoff=cutoff, enabled=enabled, clock=clock).items


def review_exact_public_top_three_snapshot(db, *, cutoff, enabled=False, clock=monotonic):
    """Call only with an already-authorized trusted Preview Firestore transport.

    Returns the whole bounded selection or raises. A capped/incomplete scan,
    unknown eligible date or winning missing asset never masquerades as empty.
    """
    if enabled is not True or getattr(db, "prefix", None) != PREFIX:
        raise Unavailable()
    deadline = clock() + SECONDS

    def check():
        if clock() >= deadline:
            raise Unavailable()

    def read(tx):
        sources = _review_visible_sources(db, tx, check)
        eligible = []
        checkpoint = timestamp(cutoff)
        for kind, collection in (("vector", "designs"), ("expert", "expertV2PublicMedia")):
            for source in sources[collection]:
                check()
                ident = source.name.rsplit("/", 1)[-1]
                moment = timestamp(source.published_at)
                if moment > checkpoint:
                    raise Unavailable()
                opaque = token(kind, ident, source.published_at)
                eligible.append((moment, kind, opaque, ident, source))
        eligible.sort(key=lambda item: item[:3], reverse=True)
        result, revisions = [], []
        for moment, kind, opaque, ident, source in eligible[:TOP]:
            check()
            published = f"{moment[0]}.{moment[1]}Z"
            if kind == "expert":
                item = _exact_expert(db, tx, source, ident, opaque, published)
            else:
                saved = read_current_regular_catalog_assets(
                    db, tx, ident, source_version=source.version, published_at=source.published_at,
                )
                descriptor = saved["descriptor"]
                if (saved["visibility"] != "current" or descriptor["kind"] != "vector"
                        or descriptor["caption"] != "Vector" or descriptor["publishedAt"] != published):
                    raise Unavailable()
                item = _item("vector", descriptor["stem"], descriptor["caption"], published,
                             saved["png"], saved["profile"], saved["pngSha256"], saved["profileSha256"])
            result.append(item)
            revisions.append(source.version)
            check()
        if len({item.stem for item in result}) != len(result):
            raise Unavailable()
        return PrivateExactGallerySnapshot(tuple(result), tuple(revisions)), []

    try:
        result = db.transact(read, read_only=True)
        check()
        return result
    except (FirestoreError, InvalidAsset, AttributeError, KeyError, OSError, OverflowError, TypeError, ValueError):
        raise Unavailable() from None
