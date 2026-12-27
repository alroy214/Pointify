"""Pure, disabled Expert share-proof contract. No route, I/O or publication.

Only trusted server adapters may construct SourceWitness and ReleaseReadback.
They are NOT wire decoders or authority supplied by an Android caller.
"""
from dataclasses import dataclass
from hashlib import sha256
import json
import re

from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_projection import token

HEX = re.compile(r"[a-f0-9]{64}")
ASSET_NAME = re.compile(r"cursor-[a-f0-9]{64}\.(?:png|pointify)")
MAX_FILE_BYTES = 2_000_000
MAX_DETAIL_BYTES = 64_000
MAX_ASSETS = 512
ORIGIN = "https://pointify-expert-preview-backup.onrender.com"
ROUTE = "/api/expert/v2/gallery/share/expert"
LIBRARY_RELEASE = "https://github.com/alroy214/Pointify/releases/download/community-cursor-library/"


def _require(ok):
    if not ok:
        raise Unavailable()


def _hex(value):
    return type(value) is str and HEX.fullmatch(value) is not None


def _digest(payload):
    return sha256(payload).hexdigest()


def _bytes(value, limit):
    return type(value) is bytes and 0 < len(value) <= limit


def _positive(value):
    return type(value) is int and value > 0


def _date(value):
    _require(type(value) is str)
    seconds, fraction = timestamp(value)
    return f"{seconds}.{fraction}Z"


@dataclass(frozen=True, repr=False)
class SourceWitness:
    """Exact current owner/visibility-fenced source plus canonical writer output.

    Adapter must use the existing _review_visible_sources and _exact_expert
    equivalents, including enrollment/erasure/published status, exact source
    revision, and a fresh guest read bracketed by the same source identity.
    Never create this witness from cached data, user fields, or a public title.
    """
    publication_id: str
    digest: str
    version: str
    published_at: str | None
    visible: bool
    png: bytes
    profile: bytes
    guest_png: bytes


@dataclass(frozen=True, repr=False)
class ReleaseReadback:
    """Independent current fixed-tag release and current Main readback.

    The asset IDs/bytes must be fetched from the same fixed release and the
    ledger/detail from the exact same observed current public Main snapshot.
    The adapter must not accept a cached, partial, staged or arbitrary release.
    """
    release_id: int
    ledger: dict
    png_id: int
    png: bytes
    profile_id: int
    profile: bytes
    detail: bytes


@dataclass(frozen=True, repr=False)
class ReleaseMetadataReadback:
    """Official fixed-release metadata, not downloaded binary bytes.

    The existing writer verifies GitHub's uploaded asset id, size and SHA-256
    against canonical bytes. A trusted anonymous read adapter must supply the
    current exact API rows and exact pinned Main ledger and detail page.
    """
    release_id: int
    ledger: dict
    png_metadata: dict
    profile_metadata: dict
    detail: bytes


@dataclass(frozen=True, repr=False)
class ShareReceipt:
    """Internal binding, emitted only after exact writer readback; no UID or media."""
    publication_id: str
    digest: str
    version: str
    stem: str
    release_id: int
    png_id: int
    profile_id: int
    profile_digest: str
    detail_digest: str

    def key(self):
        wire = json.dumps(list(self.__dict__.values()), separators=(",", ":"),
                          ensure_ascii=True).encode("ascii")
        return _digest(b"pointify-expert-share-receipt-v1\n" + wire)


def _source_stem(source):
    _require(type(source) is SourceWitness and source.visible is True
             and _hex(source.publication_id) and _hex(source.digest)
             and _bytes(source.png, MAX_FILE_BYTES) and _bytes(source.profile, MAX_FILE_BYTES)
             and _bytes(source.guest_png, MAX_FILE_BYTES) and source.guest_png == source.png
             and _digest(source.png) == source.digest)
    version = _date(source.version)
    if source.published_at is None:
        # Exact existing undated-Expert writer domain. No title or digest lookup.
        # The fresh guest read above is mandatory for this legacy lane too.
        opaque = _digest(("pointify-undated-expert-v1\n" + source.publication_id).encode("ascii"))
        published = None
    else:
        published = _date(source.published_at)
        _require(timestamp(version) >= timestamp(published))
        opaque = token("expert", source.publication_id, published)
    # Match firebase_library_exact_top._exact_expert: exact source identity,
    # writer PNG hash, canonical profile hash. Never infer stem from media alone.
    stem = "cursor-" + _digest((opaque + source.digest + _digest(source.profile)).encode("ascii"))
    return stem, version, published


def _ledger_rows(readback):
    _require(type(readback) in (ReleaseReadback, ReleaseMetadataReadback)
             and _positive(readback.release_id))
    ledger = readback.ledger
    _require(type(ledger) is dict and set(ledger) == {"schema", "release", "assets"}
             and type(ledger["schema"]) is int and ledger["schema"] == 1
             and type(ledger["release"]) is int and ledger["release"] == readback.release_id
             and type(ledger["assets"]) is list and len(ledger["assets"]) <= MAX_ASSETS)
    names, ids = {}, set()
    for row in ledger["assets"]:
        _require(type(row) is dict and set(row) == {"id", "name", "sha256", "size"}
                 and _positive(row["id"]) and type(row["name"]) is str
                 and ASSET_NAME.fullmatch(row["name"]) is not None and _hex(row["sha256"])
                 and _positive(row["size"]) and row["size"] <= MAX_FILE_BYTES
                 and row["name"] not in names and row["id"] not in ids)
        names[row["name"]] = row
        ids.add(row["id"])
    return names


def _verified_asset(rows, name, ident, expected, observed):
    _require(_positive(ident) and _bytes(observed, MAX_FILE_BYTES) and observed == expected)
    _require(rows.get(name) == {"id": ident, "name": name, "sha256": _digest(expected),
                                "size": len(expected)})


def _verified_metadata_asset(rows, name, expected, observed):
    # Same authoritative API fields as library_release_assets._asset. These
    # are release metadata commitments, not a claim of binary download.
    _require(type(observed) is dict and observed.get("name") == name
             and _positive(observed.get("id")) and type(observed.get("size")) is int
             and observed["size"] == len(expected)
             and observed.get("digest") == "sha256:" + _digest(expected)
             and observed.get("state") == "uploaded"
             and observed.get("browser_download_url") == LIBRARY_RELEASE + name)
    ident = observed["id"]
    _require(rows.get(name) == {"id": ident, "name": name, "sha256": _digest(expected),
                                "size": len(expected)})
    return ident


def _readback_receipt(source, readback):
    stem, version, published = _source_stem(source)
    rows = _ledger_rows(readback)
    if type(readback) is ReleaseMetadataReadback:
        png_id = _verified_metadata_asset(rows, stem + ".png", source.png, readback.png_metadata)
        profile_id = _verified_metadata_asset(rows, stem + ".pointify", source.profile,
                                              readback.profile_metadata)
    else:
        png_id, profile_id = readback.png_id, readback.profile_id
        _verified_asset(rows, stem + ".png", png_id, source.png, readback.png)
        _verified_asset(rows, stem + ".pointify", profile_id, source.profile, readback.profile)
    _require(_bytes(readback.detail, MAX_DETAIL_BYTES))
    return ShareReceipt(source.publication_id, source.digest, version, stem,
                        readback.release_id, png_id, profile_id,
                        _digest(source.profile), _digest(readback.detail)), published


def verify_writer_receipt(source, readback, *, exact_writer_row, exact_rendered_detail):
    """Pure writer-side proof. Persist internally only after independent readback.

    Use the exact row selected by review_exact_public_library, and the exact
    renderer bytes for its own cursors/<stem>.md. Persist no proof before the
    independent release and Main checks. Existing ledger schema is unchanged.
    """
    receipt, published = _readback_receipt(source, readback)
    _require(exact_writer_row == {"kind": "expert", "stem": receipt.stem,
                                  "caption": "Expert", "publishedAt": published}
             and _bytes(exact_rendered_detail, MAX_DETAIL_BYTES)
             and exact_rendered_detail == readback.detail)
    return receipt


def resolve_share_link(publication_id, digest, source, readback, receipts, *, enabled=False,
                       expected_key=None):
    """Return an inert candidate for a future revocable HTTPS resolver.

    The route must repeat this proof on every GET, including expected_key;
    no direct GitHub asset URL or cached fallback. Unmounted/default-off now.
    A trusted adapter must re-read source identity immediately after public
    readback and before responding. No cross-service atomic lock is implied.
    """
    if enabled is not True:
        return None
    try:
        _require(_hex(publication_id) and _hex(digest) and type(receipts) is tuple
                 and len(receipts) == 1 and type(receipts[0]) is ShareReceipt)
        current, _ = _readback_receipt(source, readback)
        _require(current.publication_id == publication_id and current.digest == digest
                 and current == receipts[0])
        key = current.key()
        _require(expected_key is None or (_hex(expected_key) and expected_key == key))
        return f"{ORIGIN}{ROUTE}/{publication_id}/{digest}/{key}"
    except (Unavailable, AttributeError, KeyError, TypeError, ValueError, OverflowError):
        return None
