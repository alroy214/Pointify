"""Private, bounded create-only migration of a reviewed three-marker Regular batch.

No API mount or data enumeration. Caller supplies exact reviewed selectors and a trusted
anonymous + same-Firestore-transaction witness good for each selector. No source writes,
date backfill, output ranking, new OAuth/IAM, or GitHub dispatch are performed here.
"""
from dataclasses import dataclass
from hashlib import sha256
import json
import logging

from firebase_gallery_regular_png import _check_png
from firestore_server import FirestoreError
from firebase_gallery_vector import KEYS as POINTER_FIELDS, Unavailable, vector_profile
from firebase_library_legacy_witness import MAX_LEGACY_CURRENT
from regular_firestore_contract import DESIGN, MAX_REGULAR_PROFILE_BYTES, PREFIX, _canonical_instant

BATCH_SIZE = 3
COLLECTION = "regularGalleryLegacyDerived"
_MAX_TOTAL_BYTES = 900_000


@dataclass(frozen=True, repr=False)
class _Observed:
    source_id: str
    source_version: str
    source_create_time: str
    published_at: str | None
    profile: bytes
    profile_sha256: str


def _normal(ts):
    seconds, nanos = _canonical_instant(ts)
    return seconds, nanos


def _witness(value, expected):
    source_id = getattr(value, "source_id", None)
    if type(source_id) is not str or DESIGN.fullmatch(source_id) is None or source_id != expected:
        raise Unavailable()
    version, created, publication = value.source_version, value.source_create_time, value.published_at
    if _normal(created) > _normal(version):
        raise Unavailable()
    if publication is not None and not _normal(created) <= _normal(publication) <= _normal(version):
        raise Unavailable()
    profile = value.profile
    digest = value.profile_sha256
    if type(profile) is not bytes or not 1 <= len(profile) <= MAX_REGULAR_PROFILE_BYTES:
        raise Unavailable()
    validated = vector_profile(_render_record(profile), owner_visible=True)
    if (type(digest) is not str or sha256(profile).hexdigest() != digest
            or json.dumps(json.loads(validated), sort_keys=True, separators=(",", ":"), allow_nan=False).encode("utf-8") != profile):
        raise Unavailable()
    return _Observed(source_id, version, created, publication, profile, digest)


def _render_record(profile):
    obj = json.loads(profile)
    if type(obj) is not dict or not POINTER_FIELDS <= obj.keys():
        raise Unavailable()
    return {"status": "published", "version": 1, "hasImage": False,
            "pointer": {key: obj[key] for key in sorted(POINTER_FIELDS)}}


def _opaque(label, *fields):
    return sha256("\n".join((label, *fields)).encode("ascii")).hexdigest()


def _path(witness):
    key = _opaque("pointify-regular-legacy-sidecar-v1", witness.source_id, witness.source_create_time,
                  witness.source_version, witness.profile_sha256)
    return COLLECTION, key


def _record(witness, png):
    _check_png(png)
    # Source-provided published_at is copied unchanged. Null is not converted to a date.
    return {"schema": 1, "sourceVersion": witness.source_version, "sourceCreateTime": witness.source_create_time,
            "publishedAt": witness.published_at, "png": png, "profile": witness.profile,
            "pngSha256": sha256(png).hexdigest(), "profileSha256": witness.profile_sha256}


def read_legacy_assets(db, tx, witness):
    """Use only from the same read transaction as the trusted current guest witness."""
    saved, = read_legacy_asset_batch(db, tx, (witness,))
    return saved


def _read_failure(reason):
    # Fixed stage only: never log source paths, counts, identities, or asset content.
    logging.getLogger("gunicorn.error").warning("regular-legacy-sidecar-proof phase=%s", reason)
    raise Unavailable()


_NO_SCOPE_DIAGNOSTIC = object()


def _valid_approved_scope(approved):
    return (type(approved) is tuple and len(approved) == BATCH_SIZE
            and all(type(item) is str and DESIGN.fullmatch(item) is not None for item in approved)
            and len(set(approved)) == BATCH_SIZE)


def _log_missing_scope(approved, observed, missing, batch_rows):
    # Internal comparison only. Identifiers and old sidecars are never logged or read.
    if not _valid_approved_scope(approved):
        stage = "admission-unavailable"
    elif missing.source_id not in approved:
        stage = "outside-approved-batch"
    elif len(observed) != BATCH_SIZE or {item.source_id for item in observed} != set(approved):
        stage = "approved-current-set-different"
    elif len(batch_rows) == BATCH_SIZE and all(row is None for row in batch_rows):
        stage = "approved-complete-batch-missing"
    else:
        stage = "approved-mixed-current"
    logging.getLogger("gunicorn.error").warning("regular-legacy-migration-scope phase=%s", stage)


def read_legacy_asset_batch(db, tx, witnesses, *, approved_scope=_NO_SCOPE_DIAGNOSTIC):
    """At most six exact sidecars, in homogeneous batches of up to three, one transaction."""
    if (getattr(db, "prefix", None) != PREFIX or type(witnesses) is not tuple
            or not 1 <= len(witnesses) <= MAX_LEGACY_CURRENT):
        _read_failure("input-invalid")
    try:
        observed = tuple(_witness(witness, witness.source_id) for witness in witnesses)
    except Unavailable:
        _read_failure("witness-invalid")
    paths = tuple(_path(item) for item in observed)
    if len(set(paths)) != len(paths):
        _read_failure("duplicate-path")
    assets = []
    missing = []
    first_missing = None
    classify = _valid_approved_scope(approved_scope)
    for offset in range(0, len(paths), BATCH_SIZE):
        batch = paths[offset:offset + BATCH_SIZE]
        try:
            rows = db.read(tx, *batch, require_complete=True)
        except FirestoreError as error:
            if error.code != "READ_CAP" or len(batch) == 1:
                raise
            # Discard only the oversized batch, then retain the existing narrow fallback.
            rows = []
            for path in batch:
                single = db.read(tx, path, require_complete=True)
                if len(single) != 1:
                    _read_failure("incomplete-batch")
                rows.extend(single)
        if len(rows) != len(batch):
            _read_failure("incomplete-batch")
        for item, row in zip(observed[offset:offset + BATCH_SIZE], rows):
            if row is None:
                if not classify:
                    if approved_scope is not _NO_SCOPE_DIAGNOSTIC:
                        _log_missing_scope(approved_scope, observed, item, rows)
                    _read_failure("sidecar-missing")
                # The existing authenticated scope is valid. Finish only the already
                # witnessed, bounded current sidecar reads; never return partial assets.
                if first_missing is None:
                    first_missing = (item, rows)
                missing.append(item)
                continue
            try:
                assets.append(_asset_from_record(item, row))
            except Unavailable:
                _read_failure("sidecar-mismatch")
    if missing:
        first, first_rows = first_missing
        _log_missing_scope(approved_scope, observed, first, first_rows)
        outside = sum(item.source_id not in approved_scope for item in missing)
        # Bounded numeric counts only; no selectors, tokens, paths, bytes or digests.
        logging.getLogger("gunicorn.error").warning(
            "regular-legacy-sidecar-classification witnessed=%d missing=%d outside-approved=%d",
            len(observed), len(missing), outside,
        )
        _read_failure("sidecar-missing")
    return tuple(assets)


def _asset_from_record(observed, stored):
    if (stored is None or type(stored.fields) is not dict or type(stored.fields.get("schema")) is not int
            or _record(observed, stored.fields.get("png")) != stored.fields):
        raise Unavailable()
    stem = "cursor-" + _opaque("pointify-regular-legacy-public-stem-v1", observed.source_id,
                               observed.source_create_time, observed.profile_sha256)
    published = observed.published_at
    if published is not None:
        base, fraction = (published[:-1].split(".", 1) + [""])[:2]
        published = f"{base}.{fraction.ljust(9, '0')}Z"
    return {"visibility": "current", "descriptor": {"kind": "vector", "stem": stem, "caption": "Vector",
                                                     "publishedAt": published},
            **{key: stored.fields[key] for key in ("png", "profile", "pngSha256", "profileSha256")}}


def persist_reviewed_legacy_regular_batch(db, selected, *, read_witness=None, render_png=None, native_pin=None):
    """Return a count of create-only writes for the exact bounded approved batch.

    read_witness(db, tx, selector) must be the trusted guest/transaction witness,
    not a caller assertion. This routine neither enables that transport nor trusts
    standalone or previously captured evidence. Any mismatch aborts all writes.
    """
    if (getattr(db, "prefix", None) != PREFIX or getattr(db, "catalog_snapshot", True) is not False
            or getattr(db, "read_deadline", None) is not None
            or type(selected) is not tuple or len(selected) != BATCH_SIZE
            or any(type(item) is not str or DESIGN.fullmatch(item) is None for item in selected)
            or len(set(selected)) != BATCH_SIZE):
        raise Unavailable()
    if read_witness is None:
        from firebase_library_legacy_witness import read_legacy_public_regular_witness
        read_witness = read_legacy_public_regular_witness
    if render_png is None:
        from regular_publication_mount import staged_renderer
        render_png = staged_renderer(native_pin)
    if not callable(read_witness) or not callable(render_png):
        raise Unavailable()

    def observe(tx):
        return tuple(_witness(read_witness(db, tx, selected_id), selected_id) for selected_id in selected)

    first = db.transact(lambda tx: (observe(tx), []), read_only=True)
    rows = tuple(_record(witness, render_png(_render_record(witness.profile), trusted_revision=_path(witness)[1]))
                 for witness in first)
    if sum(len(row["png"]) + len(row["profile"]) for row in rows) > _MAX_TOTAL_BYTES:
        raise Unavailable()

    def write(tx):
        fresh = observe(tx)
        if fresh != first:
            raise Unavailable()
        paths = tuple(_path(witness) for witness in fresh)
        existing = db.read(tx, *paths, require_complete=True)
        if len(existing) != BATCH_SIZE:
            raise Unavailable()
        writes = []
        for path, row, previous in zip(paths, rows, existing):
            if previous is None:
                writes.append(db.write(path, row, exists=False))
            elif (type(previous.fields) is not dict or type(previous.fields.get("schema")) is not int
                  or previous.fields != row):
                raise Unavailable()
        if len(writes) not in (0, BATCH_SIZE):
            raise Unavailable()
        return len(writes), writes

    return db.transact(write)
