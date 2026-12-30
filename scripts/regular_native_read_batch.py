"""Transaction-local scheduling of exact canonical Regular proof reads."""
from copy import deepcopy
import json
from hashlib import sha256

from expert_media_ingest import MAX_BYTES as MAX_REGULAR_PNG_BYTES
from firebase_gallery_catalog import Unavailable
from firebase_library_source_snapshot import _catalog_read_wave, _catalog_wave_width
from firestore_server import Document, fields
from regular_firestore_contract import DESIGN, MAX_REGULAR_PROFILE_BYTES


# Firestore returns base64 inside JSON. Keep each homogeneous media batch
# below the unchanged 1 MiB response cap using the canonical payload caps
# and a conservative 4 KiB envelope allowance per row (names, versions,
# typed fields, hash strings and JSON delimiters). Unknown/oversized rows
# still fail closed at the original transport cap; never split/retry them.
_RESPONSE_BYTES = 1_048_576
_MAX_REQUEST_BYTES = 16_384
_ROW_ENVELOPE_BYTES = 4_096
_MEDIA = {
    "regularGalleryCanonicalPng": ("png", MAX_REGULAR_PNG_BYTES, 2),
    "regularGalleryCanonicalProfile": ("profile", MAX_REGULAR_PROFILE_BYTES, 8),
}
_REPLACEMENT = {"regularGalleryReplacementHeads", "regularGalleryReplacementOperations"}


def _media_row_budget(max_payload):
    return 4 * ((max_payload + 2) // 3) + _ROW_ENVELOPE_BYTES


def _media_groups(paths, collection):
    _, max_payload, max_docs = _MEDIA[collection]
    width = min(max_docs, _RESPONSE_BYTES // _media_row_budget(max_payload))
    if width < 1:
        raise Unavailable()
    selected = tuple(path for path in paths if path[0] == collection)
    return [selected[offset:offset + width] for offset in range(0, len(selected), width)]


# A native asset proof needs several causally dependent full-document reads.
# Schedule only the exact requests made by the existing validator; never infer
# paths from unchecked metadata or share a cache beyond this transaction.
class _NeedNativeReads(BaseException):
    """Private suspension: not a missing row or a validation/transport error."""


class _CatalogLinkSeed:
    """Only unmasked, complete native classification links in this exact transaction."""
    MAX_BYTES = 16_000_000

    def __init__(self, db, tx):
        self.db, self.tx = db, tx
        self._links = {}
        self._bytes = 0

    def _scope(self, db, tx):
        if db is not self.db or tx != self.tx:
            raise Unavailable()

    def remember(self, db, tx, ident, pair):
        self._scope(db, tx)
        if (type(ident) is not str or DESIGN.fullmatch(ident) is None or ident in self._links
                or type(pair) is not tuple or len(pair) != 2 or pair[0] is None):
            raise Unavailable()
        # A missing binding is an explicitly attested missing document, not
        # a transport failure; the unchanged native validator must reject it.
        size = sum(_row_size(row) for row in pair)
        if self._bytes + size > self.MAX_BYTES:
            raise Unavailable()
        self._bytes += size
        self._links[ident] = deepcopy(pair)

    def for_window(self, db, tx, idents):
        self._scope(db, tx)
        if (type(idents) is not tuple or not 1 <= len(idents) <= 4
                or len(set(idents)) != len(idents)):
            raise Unavailable()
        reads = {}
        for ident in idents:
            if ident not in self._links:
                raise Unavailable()
            head, binding = self._links[ident]
            key = sha256(("pointify-regular-private-slot-v1\n" + ident).encode("ascii")).hexdigest()
            reads[("regularGalleryHeads", ident)] = deepcopy(head)
            reads[("regularGalleryStableSlots", key)] = deepcopy(binding)
        return reads


def _row_size(row):
    if row is None:
        return 1
    if type(row) is not Document or type(row.fields) is not dict or type(row.version) is not str:
        raise Unavailable()
    return len(json.dumps(fields(row.fields), ensure_ascii=True, allow_nan=False,
                          separators=(",", ":"))) + len(row.version)


class _NativeReadBatch:
    MAX_ROUNDS = 8
    MAX_PATHS = 160
    MAX_CACHE_BYTES = 16_000_000

    def __init__(self, db, tx, check, *, initial_reads=None):
        self.db, self.tx, self.check = db, tx, check
        self.prefix = db.prefix
        self.cache, self.pending = {}, {}
        self.creator_guest_dependencies = getattr(db, "creator_guest_dependencies", None)
        self.witness_cache, self.witness_pending = {}, {}
        self.witness_bytes = 0
        self.cache_bytes = 0
        if initial_reads is not None:
            if type(initial_reads) is not dict or len(initial_reads) > 8:
                raise Unavailable()
            for path, row in initial_reads.items():
                if path[0] not in ("regularGalleryHeads", "regularGalleryStableSlots"):
                    raise Unavailable()
                self.cache_bytes += _row_size(row)
                if self.cache_bytes > self.MAX_CACHE_BYTES:
                    raise Unavailable()
                self.cache[path] = deepcopy(row)

    def read(self, tx, *paths, mask=None, require_complete=False):
        self.check()
        if tx != self.tx or mask is not None or require_complete is not True or not paths:
            raise Unavailable()
        if len(set(paths)) != len(paths) or len(paths) > 16:
            raise Unavailable()
        missing = [path for path in paths if path not in self.cache]
        if missing:
            self.pending.update((path, None) for path in missing)
            if len(self.cache) + len(self.pending) > self.MAX_PATHS:
                raise Unavailable()
            raise _NeedNativeReads()
        return [deepcopy(self.cache[path]) for path in paths]

    def read_creator_guest_witnesses(self, tx, specs):
        self.check()
        from creator_guest_transport_scope import guest_dependencies
        guest = guest_dependencies(self, tx)
        if (guest is None or type(specs) is not tuple or not 1 <= len(specs) <= 2
                or any(spec not in guest.witnesses for spec in specs)):
            raise Unavailable()
        missing = [spec for spec in specs if spec not in self.witness_cache]
        if missing:
            self.witness_pending.update((spec, None) for spec in missing)
            if len(self.witness_cache) + len(self.witness_pending) > 30:
                raise Unavailable()
            raise _NeedNativeReads()
        return [deepcopy(self.witness_cache[spec]) for spec in specs]

    def _flush_creator_guest_witnesses(self):
        if not self.witness_pending:
            return
        pending = tuple(self.witness_pending)
        self.witness_pending.clear()
        masks = tuple(dict.fromkeys(mask for _, mask in pending))
        groups = []
        for mask in masks:
            paths = tuple(path for path, item_mask in pending if item_mask == mask)
            groups.extend((mask, paths[i:i+8]) for i in range(0, len(paths), 8))
        staged, size = {}, self.witness_bytes
        width = _catalog_wave_width(self.db)
        for offset in range(0, len(groups), width):
            chunks = tuple(groups[offset:offset+width])
            for mask, paths in chunks:
                self.check()
                names = [self.prefix + "/" + "/".join(path) for path in paths]
                request = {"transaction": self.tx, "documents": names, "mask": {"fieldPaths": list(mask)}}
                if len(json.dumps(request, ensure_ascii=True).encode("ascii")) > _MAX_REQUEST_BYTES:
                    raise Unavailable()
            jobs = tuple(lambda database, transaction, _guard, mask=mask, paths=paths:
                         database.read(transaction, *paths, mask=list(mask), require_complete=True)
                         for mask, paths in chunks)
            replies = _catalog_read_wave(self.db, self.tx, self.check, jobs)
            for (mask, paths), rows in zip(chunks, replies, strict=True):
                if type(rows) not in (list, tuple) or len(rows) != len(paths):
                    raise Unavailable()
                for path, row in zip(paths, rows, strict=True):
                    encoded = _row_size(row)
                    if encoded > 4096 or size + encoded > 128_000:
                        raise Unavailable()
                    size += encoded
                    staged[(path, mask)] = deepcopy(row)
            self.check()
        self.check()
        self.witness_cache.update(staged)
        self.witness_bytes = size

    def flush(self):
        if not self.pending and not self.witness_pending:
            raise Unavailable()
        self._flush_creator_guest_witnesses()
        if not self.pending:
            return
        paths = tuple(self.pending)
        self.pending.clear()
        # Every pending read was already requested by the unchanged proof.
        # Keep metadata batches unchanged; group homogeneous, bounded media
        # only. Replacement lookups must remain unmasked singletons.
        metadata = tuple(path for path in paths if path[0] not in _MEDIA and path[0] not in _REPLACEMENT)
        groups = [metadata[offset:offset + 8] for offset in range(0, len(metadata), 8)]
        for collection in _MEDIA:
            groups.extend(_media_groups(paths, collection))
        groups.extend((path,) for path in paths if path[0] in _REPLACEMENT)
        # Parent validates all request bounds before submitting each pair. No
        # next pair starts if either physical read or later row validation fails.
        # Results are kept private until the complete dependency round succeeds.
        staged = {}
        cache_bytes = self.cache_bytes
        width = _catalog_wave_width(self.db)
        for offset in range(0, len(groups), width):
            chunks = tuple(groups[offset:offset + width])
            for chunk in chunks:
                self.check()
                names = [self.prefix + "/" + "/".join(path) for path in chunk]
                request = {"transaction": self.tx, "documents": names}
                if len(json.dumps(request, ensure_ascii=True).encode("ascii")) > _MAX_REQUEST_BYTES:
                    raise Unavailable()
            jobs = tuple(lambda database, transaction, _guard, chunk=chunk:
                         database.read(transaction, *chunk, require_complete=True) for chunk in chunks)
            replies = _catalog_read_wave(self.db, self.tx, self.check, jobs)
            for chunk, rows in zip(chunks, replies, strict=True):
                if type(rows) not in (list, tuple) or len(rows) != len(chunk):
                    raise Unavailable()
                # The existing transport checks exact names and complete results.
                # Only the parent validates media/size bounds and mutates staging.
                for path, row in zip(chunk, rows, strict=True):
                    size = _row_size(row)
                    if row is not None and path[0] in _MEDIA:
                        key, max_payload, _ = _MEDIA[path[0]]
                        payload = row.fields.get(key)
                        encoded_fields = len(json.dumps(fields(row.fields), ensure_ascii=True, allow_nan=False))
                        row_wire = encoded_fields + len(self.prefix) + sum(map(len, path)) + len(row.version) + 512
                        if (type(payload) is not bytes or not 1 <= len(payload) <= max_payload
                                or row_wire > _media_row_budget(max_payload)):
                            raise Unavailable()
                    cache_bytes += size
                    if cache_bytes > self.MAX_CACHE_BYTES:
                        raise Unavailable()
                    staged[path] = deepcopy(row)
            self.check()
        self.check()
        self.cache.update(staged)
        self.cache_bytes = cache_bytes


def read_native_proofs(db, tx, rows, check, prove, *, catalog_seed=None, catalog_ids=()):
    """Schedule the unchanged proof for each row in one existing transaction."""
    if not callable(prove) or type(rows) is not dict:
        raise Unavailable()
    if not rows:
        return {}
    initial_reads = None
    if catalog_seed is not None:
        if type(catalog_seed) is not _CatalogLinkSeed or len(catalog_ids) != len(rows):
            raise Unavailable()
        initial_reads = catalog_seed.for_window(db, tx, catalog_ids)
    elif catalog_ids:
        raise Unavailable()
    if len(rows) == 1:
        # No single-row transport round is saved; preserve its direct proof.
        index, row = next(iter(rows.items()))
        check()
        return {index: prove(db, tx, row)}
    batch = _NativeReadBatch(db, tx, check, initial_reads=initial_reads)
    results = {}
    # The guest-only masked identity witnesses add at most three dependency rounds.
    max_rounds = batch.MAX_ROUNDS + (3 if batch.creator_guest_dependencies is not None else 0)
    for round_index in range(max_rounds + 1):
        for index, row in rows.items():
            if index in results:
                continue
            check()
            try:
                results[index] = prove(batch, tx, row)
            except _NeedNativeReads:
                pass
        if len(results) == len(rows):
            check()
            return results
        if round_index == max_rounds:
            raise Unavailable()
        batch.flush()
    raise Unavailable()
