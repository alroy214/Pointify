"""Bounded Expert-only Image page producer for a separately authorized Preview writer.

No CLI/route, token creation, enable flag changes, asset writes, or live scheduling.
Dry-run is the default. Only an already-authorized restricted transport may wire
this callback. Never use the mixed or Regular-inclusive library as its input.
"""
from dataclasses import dataclass
from hashlib import sha256
import json
import re
from time import monotonic
from urllib.error import URLError
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener
from concurrent.futures import ThreadPoolExecutor

from firebase_gallery_catalog import ID, Unavailable, timestamp
from firebase_gallery_projection import token
from firebase_library_exact_top import EXPERT_MEDIA_COLLECTION, _exact_expert
from firebase_library_source_snapshot import PREFIX, SECONDS, _scan
from firebase_library_visibility_review import _current_public_row
from firestore_server import decode_fields

PAGE_SIZE = 25
MAX_APPROVED = 100  # Full scan or fail; never silently truncate the inventory.
MAX_IMAGE = 262_144  # Exact Android asset budget.
MAX_WIRE_REPLY = 360_000
GALLERY = ("config", "communityGallery")
PAGES = "communityGalleryImagePages"
RECEIPTS = "communityGalleryImagePageReceipts"
ASSETS = "communityGalleryExpertAssets"
ASSET_BINDINGS = "communityGalleryExpertAssetBindings"
ASSET_KEYS = {"schema", "publicationId", "mime", "sha256", "hotspotX", "hotspotY", "payload"}
HEX = re.compile(r"[a-f0-9]{64}")


@dataclass(frozen=True, repr=False)
class _Approved:
    opaque: str
    source: str
    published: str
    source_version: str
    asset_version: str
    binding_version: str
    digest: str
    size: int
    x: float
    y: float


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def _validate_payload(fields, approved):
    if (type(fields) is not dict or fields.keys() != ASSET_KEYS
            or type(fields["schema"]) is not int or fields["schema"] != 1
            or fields["publicationId"] != approved.source or fields["mime"] != "image/png"
            or fields["sha256"] != approved.digest or type(fields["payload"]) is not bytes
            or len(fields["payload"]) != approved.size
            or sha256(fields["payload"]).hexdigest() != approved.digest):
        raise Unavailable()
    for field, expected in (("hotspotX", approved.x), ("hotspotY", approved.y)):
        value = fields[field]
        if type(value) not in (int, float) or not 0 <= value <= .99 or value != expected:
            raise Unavailable()


def _guest_read(opaque, *, remaining):
    """Exact anonymous HTTPS GET; no secrets, Redirect, fallback, query, or list."""
    if type(opaque) is not str or not ID.fullmatch(opaque) or remaining <= 0:
        raise Unavailable()
    path = f"{PREFIX}/{ASSETS}/{opaque}"
    req = Request(f"https://firestore.googleapis.com/v1/{path}",
                  headers={"Accept": "application/json", "Cache-Control": "no-cache"})
    try:
        with build_opener(ProxyHandler({}), _NoRedirect()).open(req, timeout=min(4, remaining)) as response:
            if response.getcode() != 200 or response.headers.get_content_type() != "application/json":
                raise Unavailable()
            limit = monotonic() + min(4, remaining)
            body = bytearray()
            while len(body) <= MAX_WIRE_REPLY:
                if monotonic() >= limit:
                    raise Unavailable()
                chunk = response.read1(min(8192, MAX_WIRE_REPLY + 1 - len(body)))
                if not chunk:
                    break
                body.extend(chunk)
            if not 1 <= len(body) <= MAX_WIRE_REPLY:
                raise Unavailable()
        doc = json.loads(body)
        if doc["name"] != path or doc.keys() != {"name", "fields", "createTime", "updateTime"}:
            raise Unavailable()
        return doc["updateTime"], decode_fields(doc["fields"])
    except (KeyError, TypeError, ValueError, OSError, URLError):
        raise Unavailable() from None


def _collect(db, tx, cutoff, check):
    core, gallery = db.read(tx, ("config", "community"), GALLERY, require_complete=True)
    if (core is None or gallery is None or core.fields.get("enabled") is not True
            or core.fields.get("publicReadEnabled") is not True or gallery.fields.get("enabled") is not True):
        raise Unavailable()
    prior = gallery.fields.get("expertImagePageRevision")
    if prior is not None and (type(prior) is not str or not HEX.fullmatch(prior)):
        raise Unavailable()
    owners, result = {}, []
    for row in _scan(db, tx, EXPERT_MEDIA_COLLECTION, check):
        check()
        # Undated records are not eligible for this newest-first feed. Never substitute createTime.
        if row.published_at is None:
            continue
        when = timestamp(row.published_at)
        if when > cutoff:
            raise Unavailable()
        if not _current_public_row(db, tx, EXPERT_MEDIA_COLLECTION, row, owners):
            continue
        if len(result) >= MAX_APPROVED:
            raise Unavailable()
        ident = row.name.rsplit("/", 1)[-1]
        opaque = token("expert", ident, row.published_at)
        exact = _exact_expert(db, tx, row, ident, opaque, f"{when[0]}.{when[1]}Z")
        if not 1 <= len(exact.png) <= MAX_IMAGE:
            raise Unavailable()
        asset, binding = db.read(tx, (ASSETS, opaque), (ASSET_BINDINGS, opaque), require_complete=True)
        if asset is None or binding is None:
            raise Unavailable()
        bd = binding.fields
        owner, owner_key = bd.get("ownerUid"), row.fields["ownerKey"]
        expected_owner = owners.get((owner, owner_key, False)) if type(owner) is str else None
        if (expected_owner is None or expected_owner[1] is not True
                or bd.keys() != {"schema", "ownerUid", "generation", "sourceId", "publishedAt",
                                 "visibility", "guestAssetReadEnabled"}
                or type(bd["schema"]) is not int or bd["schema"] != 1
                or type(bd["generation"]) is not int or bd["generation"] != expected_owner[0]
                or bd["sourceId"] != ident or bd["publishedAt"] != row.fields["publishedAt"]
                or bd["guestAssetReadEnabled"] is not True
                or type(bd["visibility"]) is not dict
                or bd["visibility"].keys() != {"vector", "owner", "expert"}
                or any(type(flag) is not bool for flag in bd["visibility"].values())):
            raise Unavailable()
        timestamp(asset.version)
        timestamp(binding.version)
        record = _Approved(opaque, ident, row.published_at, row.version, asset.version, binding.version,
                           exact.png_sha256, len(exact.png), row.fields["hotspotX"], row.fields["hotspotY"])
        _validate_payload(asset.fields, record)
        if asset.fields["payload"] != exact.png:
            raise Unavailable()
        result.append(record)
        check()
    if len({row.opaque for row in result}) != len(result):
        raise Unavailable()
    return core.version, gallery.version, prior, tuple(sorted(
        result, key=lambda row: (timestamp(row.published), row.opaque), reverse=True,
    ))


def _page_plan(approved):
    # Only opaque public IDs are projected. Hash all checked incarnations to bind the generation.
    rev = sha256(json.dumps([[r.opaque, r.digest, r.source_version, r.asset_version, r.binding_version] for r in approved],
                           separators=(",", ":")).encode("ascii")).hexdigest()
    groups = [approved[i:i + PAGE_SIZE] for i in range(0, len(approved), PAGE_SIZE)] or [()]
    names = ["latest", *[sha256(f"pointify-expert-images-v1\n{rev}\n{i}".encode("ascii")).hexdigest()
                         for i in range(1, len(groups))]]
    pages = {key: {"schema": 1, "ids": [r.opaque for r in group],
                   "next": names[i + 1] if i + 1 < len(names) else None}
             for i, (key, group) in enumerate(zip(names, groups, strict=True))}
    return rev, pages


def reconcile_expert_image_pages(db, *, cutoff, expected_revision=None, apply=False,
                                guest_read=_guest_read, clock=monotonic):
    """Prove exact current originals, and atomically reconcile only this lane if approved.

    The caller supplies an already-approved transport. A write-mode run must
    explicitly select the expected current active revision (None for initial).
    Existing authority/eligibility and per-asset rules remain critical at read time.
    """
    if (getattr(db, "prefix", None) != PREFIX or type(apply) is not bool
            or (expected_revision is not None and
                (type(expected_revision) is not str or not HEX.fullmatch(expected_revision)))):
        raise Unavailable()
    deadline = clock() + SECONDS
    checkpoint = timestamp(cutoff)

    def check():
        if clock() >= deadline:
            raise Unavailable()

    before = db.transact(lambda tx: (_collect(db, tx, checkpoint, check), []), read_only=True)
    if before[2] != expected_revision:
        raise Unavailable()
    approved = before[3]

    def verify(row):
        check()
        version, fields = guest_read(row.opaque, remaining=deadline - clock())
        if timestamp(version) != timestamp(row.asset_version):
            raise Unavailable()
        _validate_payload(fields, row)
        check()

    with ThreadPoolExecutor(max_workers=4, thread_name_prefix="pointify-expert-page-proof") as pool:
        tuple(pool.map(verify, approved))
    check()
    revision, pages = _page_plan(approved)

    def complete(tx):
        if _collect(db, tx, checkpoint, check) != before:
            raise Unavailable()
        summary = {"eligible": len(approved), "pages": len(pages), "applied": apply}
        writes = []
        for key, data in pages.items():
            page_path, receipt_path = (PAGES, key), (RECEIPTS, key)
            prior_page, prior_receipt = db.read(tx, page_path, receipt_path, require_complete=True)
            expected_receipt = {"revision": revision, "page": data}
            for path, current, desired in ((page_path, prior_page, data),
                                           (receipt_path, prior_receipt, expected_receipt)):
                if current is None:
                    if apply:
                        writes.append(db.write(path, desired, exists=False))
                elif current.fields != desired:
                    if key != "latest":
                        raise Unavailable()  # An opaque generation page is immutable.
                    if apply:
                        writes.append(db.write(path, desired, version=current.version))
            check()
        if apply and revision != before[2]:
            activation = db.write(GALLERY, {"expertImagePageRevision": revision}, version=before[1])
            activation["updateMask"] = {"fieldPaths": ["expertImagePageRevision"]}
            writes.append(activation)
        check()
        return summary, writes

    return db.transact(complete, read_only=not apply)
