"""Transaction-local scheduling of exact canonical Regular proof reads."""
from copy import deepcopy
import json

from firebase_gallery_catalog import Unavailable
from firestore_server import Document, fields


# A native asset proof needs several causally dependent full-document reads.
# Schedule only the exact requests made by the existing validator; never infer
# paths from unchecked metadata or share a cache beyond this transaction.
class _NeedNativeReads(BaseException):
    """Private suspension: not a missing row or a validation/transport error."""


class _NativeReadBatch:
    MAX_ROUNDS = 8
    MAX_PATHS = 160
    MAX_CACHE_BYTES = 16_000_000

    def __init__(self, db, tx, check):
        self.db, self.tx, self.check = db, tx, check
        self.prefix = db.prefix
        self.cache, self.pending = {}, {}
        self.cache_bytes = 0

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

    def flush(self):
        if not self.pending:
            raise Unavailable()
        paths = tuple(self.pending)
        self.pending.clear()
        # The existing full-document transport caps a response at 1 MiB.
        # Do not aggregate independent media-bearing documents: three maximum
        # 256 KiB PNGs already exceed that cap in Firestore base64 JSON.
        media = {"regularGalleryCanonicalPng", "regularGalleryCanonicalProfile",
                 "regularGalleryReplacementHeads", "regularGalleryReplacementOperations"}
        metadata = tuple(path for path in paths if path[0] not in media)
        groups = [metadata[offset:offset + 8] for offset in range(0, len(metadata), 8)]
        groups.extend((path,) for path in paths if path[0] in media)
        for chunk in groups:
            self.check()
            rows = self.db.read(self.tx, *chunk, require_complete=True)
            if type(rows) not in (list, tuple) or len(rows) != len(chunk):
                raise Unavailable()
            # Firestore.read already verifies exact names and complete responses,
            # then returns in requested order. Do not cache partially returned rows.
            staged = {}
            for path, row in zip(chunk, rows, strict=True):
                if row is not None and (type(row) is not Document or type(row.fields) is not dict):
                    raise Unavailable()
                size = 1 if row is None else len(json.dumps(
                    fields(row.fields), ensure_ascii=True, allow_nan=False, separators=(",", ":"),
                )) + len(row.version)
                self.cache_bytes += size
                if self.cache_bytes > self.MAX_CACHE_BYTES:
                    raise Unavailable()
                staged[path] = deepcopy(row)
            self.check()
            self.cache.update(staged)


def read_native_proofs(db, tx, rows, check, prove):
    """Schedule the unchanged proof for each row in one existing transaction."""
    if not callable(prove) or type(rows) is not dict:
        raise Unavailable()
    if not rows:
        return {}
    if len(rows) == 1:
        index, row = next(iter(rows.items()))
        check()
        return {index: prove(db, tx, row)}
    batch = _NativeReadBatch(db, tx, check)
    results = {}
    for round_index in range(batch.MAX_ROUNDS + 1):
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
        if round_index == batch.MAX_ROUNDS:
            raise Unavailable()
        batch.flush()
    raise Unavailable()
