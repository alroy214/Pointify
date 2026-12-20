"""Bounded internal gallery snapshots. No route, authorization, publisher or fallback."""
import json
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
MAX_LIBRARY_BYTES = 64_000_000


class LibraryCoverageUnavailable(Unavailable):
    """Public-safe aggregate reason only; never includes source identity."""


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
    return _review(db, cutoff=cutoff, enabled=enabled, clock=clock, whole=False)


def review_exact_public_library(db, *, cutoff, enabled=False, clock=monotonic):
    """Return complete library source evidence plus intended assets, in memory only.

    Release-confirmed asset digests are separate evidence; the payload map here
    is not proof that assets exist on GitHub. No owner ids or creator aliases.
    An eligible legacy row without canonical artifacts (or a stamp usable by
    that proof) rejects the entire snapshot, including rows outside top three.
    """
    return _review(db, cutoff=cutoff, enabled=enabled, clock=clock, whole=True)


def _library_evidence(items):
    rows = {"vector": [], "expert": []}
    payloads = {}
    for row in items:
        rows[row.kind].append({
            "row": {"kind": row.kind, "stem": row.stem, "caption": row.caption, "publishedAt": row.published_at},
            "pngDigest": row.png_sha256, "profileDigest": row.profile_sha256,
        })
        payloads[row.stem + ".png"] = row.png
        payloads[row.stem + ".pointify"] = row.profile
    # Commit to the common sanitized projection, not a raw Firestore tx token
    # or a cut-off timestamp. Both rows were proved together by the caller.
    digest = sha256(json.dumps(rows, sort_keys=True, separators=(",", ":")).encode("ascii")).hexdigest()
    regular, expert = ({"revision": digest, "complete": True, "rows": rows[kind]} for kind in ("vector", "expert"))
    return regular, expert, payloads


def _review(db, *, cutoff, enabled, clock, whole):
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
                if whole and source.published_at is None:
                    raise LibraryCoverageUnavailable(f"{kind}-missing-published-at")
                moment = timestamp(source.published_at)
                if moment > checkpoint:
                    raise Unavailable()
                opaque = token(kind, ident, source.published_at)
                eligible.append((moment, kind, opaque, ident, source))
        eligible.sort(key=lambda item: item[:3], reverse=True)
        result = []
        total_bytes = 0
        for moment, kind, opaque, ident, source in (eligible if whole else eligible[:TOP]):
            check()
            published = f"{moment[0]}.{moment[1]}Z"
            if kind == "expert":
                item = _exact_expert(db, tx, source, ident, opaque, published)
            else:
                try:
                    saved = read_current_regular_catalog_assets(
                        db, tx, ident, source_version=source.version, published_at=source.published_at,
                    )
                except InvalidAsset:
                    if whole:
                        raise LibraryCoverageUnavailable("regular-canonical-proof-unavailable") from None
                    raise
                descriptor = saved["descriptor"]
                if (saved["visibility"] != "current" or descriptor["kind"] != "vector"
                        or descriptor["caption"] != "Vector" or descriptor["publishedAt"] != published):
                    raise Unavailable()
                item = _item("vector", descriptor["stem"], descriptor["caption"], published,
                             saved["png"], saved["profile"], saved["pngSha256"], saved["profileSha256"])
            if whole:
                total_bytes += len(item.png) + len(item.profile)
                if total_bytes > MAX_LIBRARY_BYTES:
                    raise LibraryCoverageUnavailable("library-byte-limit")
            result.append(item)
            check()
        if len({item.stem for item in result}) != len(result):
            raise Unavailable()
        value = _library_evidence(result) if whole else tuple(result)
        return value, []

    try:
        result = db.transact(read, read_only=True)
        check()
        return result
    except (FirestoreError, InvalidAsset, AttributeError, KeyError, OSError, OverflowError, TypeError, ValueError):
        raise Unavailable() from None
