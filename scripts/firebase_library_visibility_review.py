"""Apply private source/owner proofs without exporting a library artifact."""
from datetime import datetime, timedelta, timezone
from hashlib import sha256
import logging
from time import monotonic

from firebase_gallery_attribution import NO_TRUSTED_JOB, UID, is_match, resolve_expert_owner, resolve_expert_owners_exact
from firebase_gallery_catalog import ID, Unavailable, timestamp
from firebase_gallery_vector import Unavailable as InvalidVector, vector_profile
from firebase_library_source_snapshot import COLLECTIONS, PREFIX, SECONDS, _name, _scan, _scan_catalog_sources, _transaction
from firebase_library_legacy_witness import (
    MAX_LEGACY_CURRENT, _LegacyOwnerGateCache, read_legacy_public_regular_witness,
)
from firestore_server import FirestoreError, native_erasure_operation_path


def _note_regular_denial(stage):
    logging.getLogger("gunicorn.error").warning("regular-visibility-proof phase=%s", stage)


def _owner_allowed(db, tx, uid, owner_key, *, allow_absent_generation=False):
    operations, key = native_erasure_operation_path(uid)
    # Explicit, fully attested absence of an optional hide marker is the
    # existing gallery convention. Omitted/incomplete reads are not absence.
    paths = [("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid)]
    if owner_key is not None:
        paths.append(("communityAccountVisibility", owner_key))
    generation, operation, legacy_op, fence, legacy_fence, *visibility = db.read(
        tx, ("communityAccountErasureAccountGenerations", uid),
        (operations, key), (operations, key.upper()),
        ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper()),
        *paths, mask=["createdAtMs", "state"], require_complete=True,
    )
    gen = generation.fields.get("createdAtMs") if generation else None
    if (generation is not None or not allow_absent_generation) and (type(gen) is not int or gen <= 0):
        raise Unavailable()
    states = {row.fields.get("state") for row in visibility if row is not None}
    if not states <= {"visible", "hidden"}:
        raise Unavailable()
    excluded = "hidden" in states or any(row is not None for row in (operation, legacy_op, fence, legacy_fence))
    return gen, not excluded


def _current_public_row(db, tx, collection, source, owners, *, expert_owners=None, legacy_regular_owners=None,
                        exact_expert_media_later=False, resolved_expert=None, note=lambda *_: None,
                        defer_native_catalog_exact=False):
    def deny(stage):
        if collection == "designs":
            _note_regular_denial(stage)
        raise Unavailable() from None

    if not _name(collection, source.name):
        deny("current-source-name")
    ident = source.name.rsplit("/", 1)[-1]
    def verify_current():
        current, = db.read(tx, (collection, ident), mask=list(COLLECTIONS[collection][1]), require_complete=True)
        if current is None or current.version != source.version or current.fields != source.fields:
            deny("current-source-mismatch")

    deferred = collection == "designs" and defer_native_catalog_exact
    if not deferred and not (collection == "expertV2PublicMedia" and exact_expert_media_later):
        verify_current()
    fields = source.fields
    if fields.get("status") != "published":
        deny("current-source-state")
    if collection == "designs":
        uid, owner_key = fields.get("ownerUid"), None
        if not is_match(uid, UID) or ident.rsplit("_", 1)[0] != uid:
            deny("current-owner-binding")
        try:
            vector_profile(fields, owner_visible=True)
        except InvalidVector:
            deny("current-vector")
    else:
        visibility = fields.get("publicationVisibility", "visible")
        if visibility == "hidden":
            return False
        if visibility != "visible":
            raise Unavailable()
        owner_key = fields.get("ownerKey")
        if not is_match(owner_key, ID):
            raise Unavailable()
        use_legacy = expert_owners is not None and source.published_at is None
        if resolved_expert is None:
            uid = resolve_expert_owner(db, tx, ident, owner_key, require_complete=True, distinguish_absent=use_legacy,
                                      note=note)
        else:
            if ident not in resolved_expert:
                raise Unavailable()
            uid = resolved_expert[ident]
            if uid is NO_TRUSTED_JOB and not use_legacy:
                raise Unavailable()
        if uid is NO_TRUSTED_JOB:
            uid = expert_owners.get(owner_key)
            if uid is None:
                uid = legacy_regular_owners.get(owner_key)
        if not is_match(uid, UID):
            raise Unavailable()
    allow_absent = (collection == "expertV2PublicMedia" and source.published_at is None
                    and legacy_regular_owners is not None and legacy_regular_owners.get(owner_key) == uid)
    key = uid, owner_key, allow_absent
    if key not in owners:
        if collection == "expertV2PublicMedia":
            note("expert-owner-gate")
        try:
            owners[key] = _owner_allowed(db, tx, uid, owner_key, allow_absent_generation=allow_absent)
        except Unavailable:
            deny("current-owner-gate")
    generation, allowed = owners[key]
    if not allowed:
        # Excluded rows never reach the final asset proof. Keep the original exact read.
        if deferred:
            verify_current()
        return False
    # Document createTime proves incarnation age, not a publication date.
    # It can prove that an unstamped design is not from a prior generation.
    if generation is not None:
        bound = datetime(1970, 1, 1, tzinfo=timezone.utc) + timedelta(milliseconds=generation)
        minimum = timestamp(bound.isoformat().replace("+00:00", "Z"))
        if timestamp(source.created_at) < minimum:
            deny("current-generation")
        if source.published_at is not None and timestamp(source.published_at) < minimum:
            deny("current-generation")
    if collection == "expertV2PublicMedia" and expert_owners is not None and source.published_at is not None:
        if expert_owners.setdefault(owner_key, uid) != uid:
            raise Unavailable()
    return True


def _catalog_regular_links(db, tx, rows, check):
    # The existing allowlist accepts sixteen exact paths. Groups of eight rows
    # keep both documents paired under the original same-transaction read.
    out = {}
    for offset in range(0, len(rows), 8):
        ids = [row.name.rsplit("/", 1)[-1] for row in rows[offset:offset + 8]]
        paths = []
        for ident in ids:
            slot = sha256(("pointify-regular-private-slot-v1\n" + ident).encode("ascii")).hexdigest()
            paths.extend((("regularGalleryHeads", ident), ("regularGalleryStableSlots", slot)))
        check()
        result = db.read(tx, *paths, require_complete=True)
        if len(result) != len(paths):
            _note_regular_denial("legacy-link-batch")
            raise Unavailable()
        check()
        out.update((ident, tuple(result[2 * i:2 * i + 2])) for i, ident in enumerate(ids))
    return out


def _review_visible_sources(db, tx, check, *, note=lambda *_: None, legacy_witnesses=None, guest_read=None,
                            legacy_expert_full=False, bracketed=False, defer_regular_exact=False, native_catalog_seed=None):
    """Private in-transaction seam. Do not serialize the returned source rows."""
    if (db.prefix != PREFIX or not _transaction(tx)
            or (native_catalog_seed is not None and not (bracketed and defer_regular_exact and legacy_witnesses is not None))):
        raise Unavailable()
    note("configuration")
    community, gallery = db.read(tx, ("config", "community"), ("config", "communityGallery"),
                                 mask=["enabled", "publicReadEnabled"], require_complete=True)
    if (community is None or gallery is None or community.fields.get("enabled") is not True
            or community.fields.get("publicReadEnabled") is not True or gallery.fields.get("enabled") is not True):
        raise Unavailable()
    if bracketed:
        inventory = _scan_catalog_sources(db, tx, check, note=note)
    else:
        inventory = []
        for collection in COLLECTIONS:
            note("regular-scan" if collection == "designs" else "expert-scan")
            inventory.append((collection, _scan(db, tx, collection, check)))
    owners = {}
    eligible = {}
    expert_owners = {} if legacy_expert_full else None
    regular_owners = {}
    for collection, rows in inventory:
        note("regular-visibility-proof" if collection == "designs" else "expert-visibility-proof")
        current = []
        if collection == "expertV2PublicMedia" and legacy_expert_full:
            rows = sorted(rows, key=lambda row: row.published_at is None)
        links = (_catalog_regular_links(db, tx, rows, check)
                 if bracketed and collection == "designs" and legacy_witnesses is not None else None)
        legacy_owner_cache = _LegacyOwnerGateCache(db, tx) if links is not None else None
        resolved_expert = None
        if bracketed and collection == "expertV2PublicMedia":
            pairs = []
            for row in rows:
                check()
                if not _name(collection, row.name) or row.fields.get("status") != "published":
                    raise Unavailable()
                visibility = row.fields.get("publicationVisibility", "visible")
                if visibility == "hidden":
                    continue
                if visibility != "visible" or not is_match(row.fields.get("ownerKey"), ID):
                    raise Unavailable()
                pairs.append((row.name.rsplit("/", 1)[-1], row.fields["ownerKey"]))
            resolved_expert = resolve_expert_owners_exact(db, tx, pairs, check, note=note)
        for row in rows:
            check()
            if collection == "designs" and legacy_witnesses is not None:
                ident = row.name.rsplit("/", 1)[-1]
                pair = links[ident] if links is not None else None
                if pair is None:
                    (head,) = db.read(tx, ("regularGalleryHeads", ident), require_complete=True)
                else:
                    head, _ = pair
                if head is None:
                    guest_stage = "legacy-current-proof"

                    def observe_guest(source_id):
                        nonlocal guest_stage
                        guest_stage = "legacy-guest-unavailable"
                        reply = guest_read(source_id)
                        guest_stage = "legacy-guest-missing" if reply is None else "legacy-guest-mismatch"
                        return reply

                    try:
                        witness = read_legacy_public_regular_witness(
                            db, tx, row, guest_read=observe_guest if callable(guest_read) else guest_read,
                            catalog_links=pair, _owner_gate_cache=legacy_owner_cache,
                        )
                    except Unavailable:
                        _note_regular_denial(guest_stage)
                        raise
                    if witness is not None:
                        if len(legacy_witnesses) >= MAX_LEGACY_CURRENT:
                            # The next candidate already passed the trusted legacy witness read.
                            # Report only this fixed reason; no row, count or witness leaves the reader.
                            note(None, "regular-legacy-witness-capacity")
                            raise Unavailable()
                        legacy_witnesses[ident] = (row, witness)
                        uid = row.fields.get("ownerUid")
                        if regular_owners.setdefault(sha256(uid.encode("ascii")).hexdigest(), uid) != uid:
                            raise Unavailable()
                        current.append(row)
                    check()
                    continue
            if _current_public_row(db, tx, collection, row, owners, expert_owners=expert_owners,
                                   legacy_regular_owners=regular_owners if legacy_expert_full else None,
                                   exact_expert_media_later=bracketed, resolved_expert=resolved_expert, note=note,
                                   defer_native_catalog_exact=defer_regular_exact and links is not None):
                if native_catalog_seed is not None and collection == "designs":
                    # Already read exact unmasked head + binding in this authoritative
                    # transaction. Native proof must still validate both full rows.
                    native_catalog_seed.remember(db, tx, ident, pair)
                current.append(row)
            check()
        eligible[collection] = tuple(current)
    return eligible


def review_library_visibility_counts(db, *, enabled=False, clock=monotonic):
    """Opt-in aggregate rehearsal only. No exported identities, files or grant."""
    if enabled is not True or db.prefix != PREFIX:
        raise Unavailable()
    deadline = clock() + SECONDS

    def check():
        if clock() >= deadline:
            raise Unavailable()

    def read(tx):
        sources = _review_visible_sources(db, tx, check)
        return {name: len(rows) for name, rows in sources.items()}, []

    try:
        result = db.transact(read, read_only=True)
        check()
        return result
    except (FirestoreError, AttributeError, KeyError, OSError, OverflowError, StopIteration, TypeError, ValueError):
        raise Unavailable() from None
