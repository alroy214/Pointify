"""Read-only adapter from a verified library transport to the protected publisher interface.

Transport callbacks are supplied by the future authenticated, no-redirect
caller. This module opens no connections, owns no credentials, and adds no
workflow or export. A manifest without its same-revision catalog rows is
not enough to render a library.
"""
from copy import deepcopy
from dataclasses import dataclass
from hashlib import sha256
import json
from time import monotonic

from library_release_assets import HEX, LIMIT, MAX_PAGES, MAX_TOTAL, NAME, Unavailable
from regular_render_gallery_preflight import ORIGIN
from render_creator_github_files import _library_source

MAX_MANIFEST_BYTES = 350_000
SECONDS = 45


@dataclass(frozen=True, repr=False)
class ManifestReply:
    origin: str
    body: bytes


@dataclass(frozen=True, repr=False)
class CatalogReply:
    origin: str
    regular: dict
    expert: dict


@dataclass(frozen=True, repr=False)
class FileReply:
    origin: str
    revision: str
    name: str
    body: bytes


def _metadata(reply):
    if (type(reply) is not ManifestReply or reply.origin != ORIGIN or type(reply.body) is not bytes
            or not 1 <= len(reply.body) <= MAX_MANIFEST_BYTES):
        raise Unavailable()
    data = json.loads(reply.body)
    if (type(data) is not dict or data.keys() != {"schema", "revision", "assets"}
            or type(data["schema"]) is not int or data["schema"] != 1
            or type(data["revision"]) is not str or HEX.fullmatch(data["revision"]) is None
            or type(data["assets"]) is not list or len(data["assets"]) >= MAX_PAGES * 100
            or json.dumps(data, sort_keys=True, separators=(",", ":")).encode("ascii") != reply.body):
        raise Unavailable()
    previous, total = "", 0
    expected, pairs = {}, {}
    for row in data["assets"]:
        if type(row) is not dict or row.keys() != {"file", "bytes", "sha256"}:
            raise Unavailable()
        name, length, digest = (row[k] for k in ("file", "bytes", "sha256"))
        if (type(name) is not str or NAME.fullmatch(name) is None or name <= previous
                or type(length) is not int or not 1 <= length <= LIMIT
                or type(digest) is not str or HEX.fullmatch(digest) is None):
            raise Unavailable()
        stem, suffix = name.split(".")
        pairs.setdefault(stem, set()).add(suffix)
        total += length
        if total > MAX_TOTAL:
            raise Unavailable()
        expected[name] = length, digest
        previous = name
    if any(pair != {"png", "pointify"} for pair in pairs.values()):
        raise Unavailable()
    return data["revision"], expected


def _catalog(reply, revision, expected):
    if type(reply) is not CatalogReply or reply.origin != ORIGIN:
        raise Unavailable()
    stems = set()
    digests = {name: digest for name, (_, digest) in expected.items()}
    rows = {}
    snapshots = []
    for kind, source in (("vector", reply.regular), ("expert", reply.expert)):
        if (type(source) is not dict or source.get("revision") != revision
                or type(source.get("rows")) is not list or len(source["rows"]) >= MAX_PAGES * 50):
            raise Unavailable()
        _library_source(source, kind=kind, public_assets=digests, stems=stems)
        rows[kind] = source["rows"]
        snapshots.append(deepcopy(source))
    if expected.keys() != {f"{stem}.{suffix}" for stem in stems for suffix in ("png", "pointify")}:
        raise Unavailable()
    canonical = json.dumps(rows, sort_keys=True, separators=(",", ":")).encode("ascii")
    if sha256(canonical).hexdigest() != revision:
        raise Unavailable()
    return tuple(snapshots)


def read_verified_library_snapshot(*, read_manifest, read_catalog, read_file, clock=monotonic):
    """Return #500's complete snapshot tuple or fail without any partial result.

    Callbacks get a read budget to enforce at the transport boundary before
    buffering. Catalog and file reads are pinned to the manifest revision.
    Final manifest recheck detects supersession while files were being read.
    """
    if not all(callable(callback) for callback in (read_manifest, read_catalog, read_file, clock)):
        raise Unavailable()
    deadline = clock() + SECONDS

    def remaining():
        seconds = deadline - clock()
        if seconds <= 0:
            raise Unavailable()
        return seconds

    try:
        initial = read_manifest(max_bytes=MAX_MANIFEST_BYTES, timeout=remaining())
        revision, expected = _metadata(initial)
        regular, expert = _catalog(read_catalog(revision, max_bytes=MAX_MANIFEST_BYTES, timeout=remaining()),
                                   revision, expected)
        assets = {}
        for name, (length, digest) in expected.items():
            reply = read_file(revision, name, sha256_digest=digest, max_bytes=length, timeout=remaining())
            if (type(reply) is not FileReply or reply.origin != ORIGIN or reply.revision != revision
                    or reply.name != name or type(reply.body) is not bytes or len(reply.body) != length
                    or sha256(reply.body).hexdigest() != digest):
                raise Unavailable()
            assets[name] = reply.body
        fresh = read_manifest(max_bytes=MAX_MANIFEST_BYTES, timeout=remaining())
        if _metadata(fresh) != (revision, expected) or fresh.body != initial.body:
            raise Unavailable()
        remaining()
        return regular, expert, assets
    except Exception:
        raise Unavailable() from None
