"""Bounded internal top-three snapshot. No route, authorization, network publication or fallback."""
from dataclasses import dataclass
from hashlib import sha256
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
        result = []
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
            check()
        if len({item.stem for item in result}) != len(result):
            raise Unavailable()
        return tuple(result), []

    try:
        result = db.transact(read, read_only=True)
        check()
        return result
    except (FirestoreError, InvalidAsset, AttributeError, KeyError, OSError, OverflowError, TypeError, ValueError):
        raise Unavailable() from None
