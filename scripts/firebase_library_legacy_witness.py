"""Independent guest witness for a bounded, explicitly reviewed legacy Regular lane."""
from dataclasses import dataclass, field
from hashlib import sha256
import json
from time import monotonic
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

from firebase_gallery_attribution import UID, is_match
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_vector import Unavailable as InvalidVector, vector_profile
from firebase_library_source_snapshot import COLLECTIONS, PREFIX, PrivateCatalogRow, _name, _page, _transaction
from firestore_server import Timestamp, decode_fields, gallery_read_deadline, native_erasure_operation_path

MAX_LEGACY_CURRENT = 6
MAX_REPLY = 16_384
FIELDS = COLLECTIONS["designs"][1]
ORIGIN = "https://firestore.googleapis.com"


@dataclass(frozen=True, repr=False)
class LegacyRegularWitness:
    source_id: str
    source_version: str
    source_create_time: str
    published_at: str | None
    profile: bytes = field(repr=False)
    profile_sha256: str


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *_args, **_kwargs):
        return None


def _object(pairs):
    data = dict(pairs)
    if len(data) != len(pairs):
        raise Unavailable()
    return data


def read_public_legacy_vector(source_id):
    """One fixed exact Firestore guest GET; no auth, proxy, redirects, list or arbitrary URL."""
    name = f"{PREFIX}/designs/{source_id}"
    if type(source_id) is not str or not _name("designs", name):
        raise Unavailable()
    query = urlencode([("mask.fieldPaths", key) for key in FIELDS])
    url = f"{ORIGIN}/v1/{name}?{query}"
    request = Request(url, headers={"Accept": "application/json", "Cache-Control": "no-store"}, method="GET")
    deadline = monotonic() + 4
    shared = gallery_read_deadline()
    if shared is not None:
        deadline = min(deadline, shared)
    try:
        remaining = 4 if shared is None else deadline - monotonic()
        if remaining <= 0:
            raise Unavailable()
        with build_opener(ProxyHandler({}), _NoRedirect()).open(request, timeout=remaining) as response:
            if monotonic() >= deadline:
                raise Unavailable()
            length = response.headers.get("Content-Length")
            if (response.status != 200 or response.geturl() != url
                    or response.headers.get_content_type() != "application/json"
                    or response.headers.get("Content-Encoding")
                    or (length is not None and (not length.isascii() or not length.isdecimal()
                                                or len(length) > 5 or not 1 <= int(length) <= MAX_REPLY))):
                raise Unavailable()
            payload = bytearray()
            while len(payload) <= MAX_REPLY:
                if monotonic() >= deadline:
                    raise Unavailable()
                chunk = response.read1(min(4_096, MAX_REPLY + 1 - len(payload)))
                if monotonic() >= deadline:
                    raise Unavailable()
                if not chunk:
                    break
                payload.extend(chunk)
            if not 1 <= len(payload) <= MAX_REPLY or (length is not None and len(payload) != int(length)):
                raise Unavailable()
        return json.loads(payload, object_pairs_hook=_object)
    except (OSError, ValueError, TypeError):
        raise Unavailable() from None


def _capture_tx_source(db, tx, source_id):
    name = f"{PREFIX}/designs/{source_id}"
    if not _name("designs", name):
        raise Unavailable()
    rows = db.request("POST", ":batchGet", {
        "documents": [name], "transaction": tx, "mask": {"fieldPaths": list(FIELDS)},
    })
    if (type(rows) is not list or len(rows) != 1 or type(rows[0]) is not dict
            or set(rows[0]) != {"found", "readTime"}):
        raise Unavailable()
    found, = _page([{"document": rows[0]["found"], "readTime": rows[0]["readTime"]}], "designs", None)
    if found.name != name:
        raise Unavailable()
    return found


def _canonical_profile(fields):
    profile = vector_profile(fields, owner_visible=True)
    return json.dumps(json.loads(profile), sort_keys=True, separators=(",", ":"), allow_nan=False).encode("ascii")


def _source_profile(source):
    if (type(source) is not PrivateCatalogRow or not _name("designs", source.name)
            or source.created_at is None or timestamp(source.created_at) > timestamp(source.version)):
        raise Unavailable()
    source_id = source.name.rsplit("/", 1)[-1]
    uid = source.fields.get("ownerUid")
    if not is_match(uid, UID) or source_id.rsplit("_", 1)[0] != uid:
        raise Unavailable()
    published_at = source.fields.get("publishedAt")
    if (("publishedAt" in source.fields and type(published_at) is not Timestamp)
            or (published_at.value if published_at else None) != source.published_at
            or (published_at is not None and timestamp(published_at.value) > timestamp(source.version))):
        raise Unavailable()
    try:
        return source_id, uid, _canonical_profile(source.fields)
    except InvalidVector:
        raise Unavailable() from None


def verify_legacy_public_guest(source, *, guest_read=None):
    """Check exact live public row/bytes; anonymous lookup is not a generation assertion."""
    source_id, _, profile = _source_profile(source)
    reply = (read_public_legacy_vector if guest_read is None else guest_read)(source_id)
    if (type(reply) is not dict or set(reply) != {"name", "fields", "createTime", "updateTime"}
            or reply["name"] != source.name or timestamp(reply["createTime"]) != timestamp(source.created_at)
            or timestamp(reply["updateTime"]) != timestamp(source.version)
            or type(reply["fields"]) is not dict
            or any(type(v) is not dict or len(v) != 1 for v in reply["fields"].values())):
        raise Unavailable()
    try:
        guest_fields = decode_fields(reply["fields"])
        if guest_fields != source.fields or _canonical_profile(guest_fields) != profile:
            raise Unavailable()
    except (InvalidVector, KeyError, TypeError, ValueError):
        raise Unavailable() from None
    digest = sha256(profile).hexdigest()
    return LegacyRegularWitness(source_id, source.version, source.created_at, source.published_at, profile, digest)


def _legacy_owner_allowed(db, tx, uid):
    operations, key = native_erasure_operation_path(uid)
    operation, upper_operation, fence, upper_fence, vector, owner = db.read(
        tx, (operations, key), (operations, key.upper()),
        ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper()),
        ("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid),
        mask=["state", "createdAtMs"], require_complete=True,
    )
    markers = {row.fields.get("state") for row in (vector, owner) if row is not None}
    if not markers <= {"visible", "hidden"}:
        raise Unavailable()
    return "hidden" not in markers and not any(
        row is not None for row in (operation, upper_operation, fence, upper_fence))


class _LegacyOwnerGateCache:
    """Exact owner-scoped reads reused only within one authoritative transaction."""

    def __init__(self, db, tx):
        if getattr(db, "prefix", None) != PREFIX or not _transaction(tx):
            raise Unavailable()
        self._db, self._tx, self._owners = db, tx, {}

    def allowed(self, db, tx, uid):
        if db is not self._db or tx != self._tx or not is_match(uid, UID):
            raise Unavailable()
        if uid not in self._owners:
            self._owners[uid] = _legacy_owner_allowed(db, tx, uid)
        return self._owners[uid]


def read_legacy_public_regular_witness(db, tx, source_or_id, *, guest_read=None, catalog_links=None,
                                       _owner_gate_cache=None):
    """Require exact current source and explicit gates in one transaction, then independent public proof.

    Return None only for explicit exclusion by hide/erasure evidence. A denied,
    stale, or absent guest record is never treated as an ordinary tombstone.
    """
    if getattr(db, "prefix", None) != PREFIX or not _transaction(tx):
        raise Unavailable()
    source = _capture_tx_source(db, tx, source_or_id) if type(source_or_id) is str else source_or_id
    if type(source) is not PrivateCatalogRow or not _name("designs", source.name):
        raise Unavailable()
    source_id = source.name.rsplit("/", 1)[-1]
    uid = source.fields.get("ownerUid")
    if not is_match(uid, UID) or source_id.rsplit("_", 1)[0] != uid:
        raise Unavailable()
    if catalog_links is None:
        (current,) = db.read(tx, ("designs", source_id), mask=list(FIELDS), require_complete=True)
        if current is None or current.version != source.version or current.fields != source.fields:
            raise Unavailable()
    elif type(source_or_id) is not PrivateCatalogRow or type(catalog_links) is not tuple or len(catalog_links) != 2:
        raise Unavailable()
    if _owner_gate_cache is not None:
        if type(_owner_gate_cache) is not _LegacyOwnerGateCache or catalog_links is None:
            raise Unavailable()
        owner_allowed = _owner_gate_cache.allowed(db, tx, uid)
    else:
        owner_allowed = _legacy_owner_allowed(db, tx, uid)
    if not owner_allowed:
        return None
    stable = sha256(("pointify-regular-private-slot-v1\n" + source_id).encode("ascii")).hexdigest()
    head, binding = (db.read(
        tx, ("regularGalleryHeads", source_id), ("regularGalleryStableSlots", stable), require_complete=True,
    ) if catalog_links is None else catalog_links)
    if head is not None or binding is not None:
        raise Unavailable()
    return verify_legacy_public_guest(source, guest_read=guest_read)
