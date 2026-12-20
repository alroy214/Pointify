"""Private materialized gallery catalog records; no reader is mounted here."""

from dataclasses import dataclass
from hashlib import sha256
import json
import re

from firebase_gallery_vector import Unavailable

PREFIX = "projects/pointify-community-preview/databases/(default)/documents"
HEAD = ("publicCursorLibraryControl", "head")
SHARDS = "publicCursorLibraryShards"
HEX = re.compile(r"[0-9a-f]{64}")
STEM = re.compile(r"cursor-[0-9a-f]{64}")
DATE = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{9}Z")
VERSION = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,9})?Z")
MAX_CURSOR_ROWS = 96
MAX_SHARDS = 8
ROWS_PER_SHARD = 12
MAX_REVISION = 2**63 - 1


def _hex(value):
    return type(value) is str and HEX.fullmatch(value) is not None


def _digest(value):
    return sha256(json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False).encode("ascii")).hexdigest()


@dataclass(frozen=True)
class CatalogHead:
    revision: int
    change: str
    ready: bool
    generation: str | None = None
    count: int = 0
    shard_digests: tuple[str, ...] = ()


def parse_head(fields):
    if (type(fields) is not dict or type(fields.get("schema")) is not int or fields["schema"] != 1
            or type(fields.get("revision")) is not int or not 1 <= fields["revision"] <= MAX_REVISION
            or not _hex(fields.get("change")) or fields.get("state") not in ("dirty", "ready")):
        raise Unavailable()
    basic = {"schema", "revision", "change", "state"}
    if fields["state"] == "dirty":
        if set(fields) != basic:
            raise Unavailable()
        return CatalogHead(fields["revision"], fields["change"], False)
    count = fields.get("count")
    digests = fields.get("shardDigests")
    if (set(fields) != basic | {"generation", "count", "shardDigests"} or not _hex(fields.get("generation"))
            or type(count) is not int or not 0 <= count <= MAX_CURSOR_ROWS
            or type(digests) is not list or len(digests) != (count + ROWS_PER_SHARD - 1) // ROWS_PER_SHARD
            or len(digests) > MAX_SHARDS or not all(_hex(value) for value in digests)
            or len(digests) != len(set(digests))):
        raise Unavailable()
    return CatalogHead(fields["revision"], fields["change"], True, fields["generation"], count, tuple(digests))


@dataclass(frozen=True)
class CatalogRow:
    stem: str
    kind: str
    published_at: str | None
    png_sha256: str
    profile_sha256: str


def _row(record):
    if (type(record) is not dict or set(record) != {"stem", "kind", "publishedAt", "pngSha256", "profileSha256"}
            or type(record["stem"]) is not str or STEM.fullmatch(record["stem"]) is None
            or record["kind"] not in ("vector", "expert")
            or not _hex(record["pngSha256"]) or not _hex(record["profileSha256"])):
        raise Unavailable()
    moment = record["publishedAt"]
    if moment is not None:
        if type(moment) is not str or DATE.fullmatch(moment) is None:
            raise Unavailable()
        from datetime import datetime
        try:
            datetime.fromisoformat(moment[:19])
        except ValueError:
            raise Unavailable() from None
    return CatalogRow(record["stem"], record["kind"], moment, record["pngSha256"], record["profileSha256"])


def shard_path(head, index):
    if (type(head) is not CatalogHead or head.ready is not True or not _hex(head.generation)
            or type(index) is not int or not 0 <= index < min(MAX_SHARDS, len(head.shard_digests))):
        raise Unavailable()
    return SHARDS, head.generation + "-" + str(index)


def parse_generation(head_record, shards):
    """Dirty, missing, extra, stale, malformed or incomplete output is never readable."""
    head = parse_head(head_record)
    if not head.ready or type(shards) is not dict:
        raise Unavailable()
    paths = tuple(shard_path(head, index) for index in range(len(head.shard_digests)))
    if set(shards) != set(paths):
        raise Unavailable()
    out = []
    for index, path in enumerate(paths):
        record = shards[path]
        if (type(record) is not dict or set(record) != {"schema", "generation", "revision", "index", "rows"}
                or type(record["schema"]) is not int or record["schema"] != 1 or record["generation"] != head.generation
                or type(record["revision"]) is not int or record["revision"] != head.revision
                or type(record["index"]) is not int or record["index"] != index or type(record["rows"]) is not list
                or len(record["rows"]) != min(ROWS_PER_SHARD, head.count - index * ROWS_PER_SHARD)):
            raise Unavailable()
        rows = tuple(_row(row) for row in record["rows"])
        if _digest(record) != head.shard_digests[index]:
            raise Unavailable()
        out.extend(rows)
    if len(out) != head.count or len({row.stem for row in out}) != head.count:
        raise Unavailable()
    return tuple(out)


def prepare_regular_catalog_dirty(db, transaction, stable_id):
    return _prepare_catalog_dirty(db, transaction, stable_id, "regular-final")


def prepare_expert_catalog_dirty(db, transaction, publication_id, action):
    if action not in ("expert-publish", "expert-withdraw"):
        raise Unavailable()
    return _prepare_catalog_dirty(db, transaction, publication_id, action)


def prepare_account_visibility_catalog_dirty(db, transaction, owner_digest, action):
    if action not in ("hide", "restore"):
        raise Unavailable()
    return _prepare_catalog_dirty(db, transaction, owner_digest, "account-" + action)


def _prepare_catalog_dirty(db, transaction, stable_id, action):
    """Prepare an exact head CAS write in the caller's same canonical transaction.

    The current marker is a wake selector, not authority. Never write ready from
    a per-item operation, and never preserve a stale ready generation on mutation.
    """
    if (getattr(db, "prefix", None) != PREFIX or type(transaction) is not str or not transaction
            or not _hex(stable_id)):
        raise Unavailable()
    (before,) = db.read(transaction, HEAD, require_complete=True)
    revision = 1
    options = {"exists": False}
    if before is not None:
        existing = parse_head(before.fields)
        if (existing.revision >= MAX_REVISION or type(before.version) is not str
                or VERSION.fullmatch(before.version) is None):
            raise Unavailable()
        revision = existing.revision + 1
        options = {"version": before.version}
    marker = _digest({"domain": "pointify-cursor-library-" + action + "-v1", "revision": revision, "stable": stable_id})
    return db.write(HEAD, {"schema": 1, "revision": revision, "state": "dirty", "change": marker}, **options)
