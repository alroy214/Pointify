"""Unmounted Expert PNG producer for exact authenticated native confirmation.

The caller must add prepare_intent's create-only write to the actual native
publish transaction (never to the existing-published no-op branch), after
verified creator enrollment and the native review digest check. This private
receipt fences new publications from historical redrive. No HTTP endpoint,
provider, credentials, or public Rules are modified by this module.
"""
from datetime import datetime, timezone
from hashlib import sha256
import re

import expert_credit_projection as credit
from creator_portfolio_enrollment import (
    CreatorEnrollmentUnavailable, resolve_existing_creator_enrollment_for_owner,
)
from firebase_expert_image_pages import (
    ASSETS, BINDINGS, CURRENT, PAGES, RECEIPTS, PREFIX, _complete, _fields,
    _ordered_pages, _proven_asset, plan_pages, prepare_page_transition, token,
)
from firebase_gallery_catalog import Unavailable, timestamp
from firestore_server import Timestamp

INTENTS = "expertGalleryDirectProjection"
OWNER_PENDING = "communityGalleryOwnerPendingExpertIntents"
HEX = re.compile(r"[a-f0-9]{64}")
UID = re.compile(r"[A-Za-z0-9_-]{1,128}")


def _identity(uid, job, digest):
    if (type(uid) is not str or not UID.fullmatch(uid)
            or type(job) is not str or not HEX.fullmatch(job)
            or type(digest) is not str or not HEX.fullmatch(digest)):
        raise Unavailable()
    owner = sha256(uid.encode("ascii")).hexdigest()
    identifier = owner + "-" + job
    source = sha256(identifier.encode("ascii")).hexdigest()
    return owner, identifier, source


def _receipt(owner, source, digest, generation, state):
    if type(generation) is not int or generation <= 0:
        raise Unavailable()
    return {"schema": 1, "ownerKey": owner, "sourceId": source,
            "sha256": digest, "generation": generation, "state": state}


def _pending_ids(row):
    return credit._owner_credit_ids(row)


def _pending_write(db, owner, row, ids):
    ordered = sorted(set(ids))
    if len(ordered) > credit.MAX_OWNER_CREDITS:
        raise Unavailable()
    return credit._write(db, (OWNER_PENDING, owner), row, {"schema": 1, "ids": ordered})


def prepare_intent(db, tx, *, uid, job, digest, verified_creator_scope):
    """Only in new native commit; creator scope comes from trusted native transaction."""
    owner, _, source = _identity(uid, job, digest)
    if (db.prefix != PREFIX or getattr(verified_creator_scope, "uid", None) != uid):
        raise Unavailable()
    receipt = _receipt(owner, source, digest, verified_creator_scope.generation, "pending")
    config, gallery, prior, pending = _complete(db, tx, ("config", "community"), CURRENT, (INTENTS, source), (OWNER_PENDING, owner))
    if not credit._config_enabled(config) or _fields(gallery).get("enabled") is not True or prior is not None:
        raise Unavailable()
    tracked = _pending_ids(pending)
    if source in tracked:
        raise Unavailable()
    return [db.write((INTENTS, source), receipt, exists=False),
            *_pending_write(db, owner, pending, tracked + [source])]


def _published_ms(stamp):
    if type(stamp) is not Timestamp:
        raise Unavailable()
    seconds, fraction = timestamp(stamp.value)
    return int(datetime.strptime(seconds, "%Y-%m-%dT%H:%M:%S").replace(
        tzinfo=timezone.utc).timestamp()) * 1000 + int(fraction[:3])


def _same_or_newly_present(prior, current):
    # _proven_asset has already re-proved all 3 current marker states visible
    # (or positively absent). Restore may materialize a formerly absent marker.
    # Losing a previously required marker is not accepted as a successful restore.
    return (type(prior) is dict and set(prior) == set(current)
            and all(type(prior[k]) is bool and (not prior[k] or current[k]) for k in current))


def _ordered_insert(db, tx, ids, opaque, binding):
    # Read only existing bounded private bindings, never sibling payloads or users.
    # Check exact canonical ID and current deterministic order before insertion.
    seen_sources = {binding["sourceId"]}
    keys = {opaque: (timestamp(binding["publishedAt"].value), opaque)}
    for offset in range(0, len(ids), 8):
        batch = ids[offset:offset + 8]
        rows = _complete(db, tx, *((BINDINGS, ident) for ident in batch))
        for ident, row in zip(batch, rows, strict=True):
            value = _fields(row)
            source, stamp = value.get("sourceId"), value.get("publishedAt")
            visibility = value.get("visibility")
            if (set(value) != {"schema", "ownerUid", "generation", "sourceId", "publishedAt",
                               "visibility", "guestAssetReadEnabled"}
                    or type(value["schema"]) is not int or value["schema"] != 1
                    or type(value.get("ownerUid")) is not str or not UID.fullmatch(value["ownerUid"])
                    or type(value.get("generation")) is not int or value["generation"] <= 0
                    or type(source) is not str or not HEX.fullmatch(source) or source in seen_sources
                    or type(stamp) is not Timestamp or token("expert", source, stamp.value) != ident
                    or type(visibility) is not dict or set(visibility) != {"vector", "owner", "expert"}
                    or any(type(v) is not bool for v in visibility.values())
                    or value.get("guestAssetReadEnabled") is not True):
                raise Unavailable()
            seen_sources.add(source)
            keys[ident] = (timestamp(stamp.value), ident)
    if sorted(ids, key=keys.__getitem__, reverse=True) != ids:
        raise Unavailable()
    return sorted([*ids, opaque], key=keys.__getitem__, reverse=True)


def publish_verified_png(db, *, uid, job, digest, verify_only=False):
    """One same-snapshot projection transaction; return only positive exact proof.

    Called after acknowledged native commit (or authenticated retry of its same
    existing private intent). A failed/ambiguous commit is NOT success.
    Never accepts historical media without this intent.
    """
    owner, identifier, source = _identity(uid, job, digest)
    if db.prefix != PREFIX or type(verify_only) is not bool:
        raise Unavailable()

    def prepare(tx):
        config, gallery, intent, trusted, review, pending = _complete(
            db, tx, ("config", "community"), CURRENT, (INTENTS, source),
            ("expertV2TrustedJobs", identifier), ("expertV2PrivateReviews", identifier), (OWNER_PENDING, owner),
        )
        if not credit._config_enabled(config):
            raise Unavailable()
        gf, rf, st, rv = map(_fields, (gallery, intent, trusted, review))
        pending_ids = _pending_ids(pending)
        if pending is None or ((source in pending_ids) != (rf.get("state") == "pending")):
            raise Unavailable()
        generation = rf.get("generation")
        state = rf.get("state")
        if (state not in ("pending", "accepted")
                or rf != _receipt(owner, source, digest, generation, state)
                or gf.get("enabled") is not True or type(gf.get("expertImagePageRevision")) is not str
                or not HEX.fullmatch(gf["expertImagePageRevision"])
                or st.get("status") != "published" or st.get("owner") != owner
                or st.get("publicationId") != source or st.get("publicationWithdrawn") is True
                or st.get("reviewSha256") != digest or rv.get("ownerUid") != uid
                or rv.get("sha256") != digest):
            raise Unavailable()

        # Native proven PNG bytes/digest, exact source reverse attribution,
        # real persisted REQUEST_TIME, current owner generation and erasure.
        opaque, asset, binding, _ignored_untrusted_credit = _proven_asset(db, tx, source, digest)
        if (binding["ownerUid"] != uid or binding["generation"] != generation
                or generation > _published_ms(rv.get("createdAt"))
                or _published_ms(rv.get("createdAt")) > _published_ms(binding["publishedAt"])):
            raise Unavailable()
        try:
            scope = resolve_existing_creator_enrollment_for_owner(db, tx, uid)
        except CreatorEnrollmentUnavailable:
            raise Unavailable() from None
        if (scope.uid != uid or scope.generation != generation
                or credit.HANDLE_RE.fullmatch(scope.public_name) is None):
            raise Unavailable()

        public_credit = {"schema": 1, "publicationId": source, "sha256": digest,
                         "title": credit.CANONICAL_EXPERT_TITLE, "creator": scope.public_name}
        vis = binding["visibility"]
        private_credit = public_credit | {"id": opaque, "uid": uid, "generation": generation,
                                          "vectorMarker": vis["vector"], "ownerMarker": vis["owner"],
                                          "expertMarker": vis["expert"]}
        revision = gf["expertImagePageRevision"]
        ids = _ordered_pages(db, tx, revision)
        if plan_pages(ids)[0] != revision:
            raise Unavailable()
        asset_row, bind_row, credit_row, credit_bind, index = _complete(
            db, tx, (ASSETS, opaque), (BINDINGS, opaque),
            (credit.CREDITS, opaque), (credit.CREDIT_BINDINGS, opaque),
            (credit.OWNER_CREDITS, owner),
        )
        tracked = credit._owner_credit_ids(index)

        if state == "accepted":
            prior_binding, prior_credit = _fields(bind_row), _fields(credit_bind)
            prior_vis = prior_binding.get("visibility")
            mapped_bits = {"vector": prior_credit.get("vectorMarker"),
                           "owner": prior_credit.get("ownerMarker"),
                           "expert": prior_credit.get("expertMarker")}
            if (opaque not in ids or opaque not in tracked or _fields(asset_row) != asset
                    or type(_fields(asset_row).get("schema")) is not int
                    or type(prior_binding.get("schema")) is not int
                    or prior_binding != binding | {"visibility": prior_vis}
                    or _fields(credit_row) != public_credit
                    or prior_credit != private_credit | {"vectorMarker": mapped_bits["vector"],
                                                         "ownerMarker": mapped_bits["owner"],
                                                         "expertMarker": mapped_bits["expert"]}
                    or not _same_or_newly_present(prior_vis, vis)
                    or not _same_or_newly_present(mapped_bits, vis) or mapped_bits != prior_vis
                    or credit._validate_prior(credit_row, credit_bind, opaque) != "current"
                    or len({asset_row.version, bind_row.version, credit_row.version,
                            credit_bind.version, intent.version}) != 1):
                raise Unavailable()
            return True, []
        if verify_only:
            raise Unavailable()  # Owner status must never admit, repair or dispatch.
        if (opaque in ids or opaque in tracked
                or any(row is not None for row in (asset_row, bind_row, credit_row, credit_bind))):
            raise Unavailable()  # Never adopt partial/legacy credit or resurrect a tombstone.
        new_revision, page_writes = prepare_page_transition(db, tx, ids, _ordered_insert(db, tx, ids, opaque, binding))

        writes = [
            db.write((ASSETS, opaque), asset, exists=False),
            db.write((BINDINGS, opaque), binding, exists=False),
            db.write((credit.CREDITS, opaque), public_credit, exists=False),
            db.write((credit.CREDIT_BINDINGS, opaque), private_credit, exists=False),
            *credit._owner_credit_write(db, owner, index, tracked + [opaque]),
            *_pending_write(db, owner, pending, [x for x in pending_ids if x != source]),
        ]
        writes.extend(page_writes)
        change = db.write(CURRENT, {"expertImagePageRevision": new_revision}, version=gallery.version)
        change["updateMask"] = {"fieldPaths": ["expertImagePageRevision"]}
        writes.extend((change, *credit._bump_signal(db, tx),
                       db.write((INTENTS, source), rf | {"state": "accepted"}, version=intent.version)))
        return True, writes

    try:
        return db.transact(prepare, read_only=verify_only) is True
    except credit.Unavailable:
        # The existing credit module uses a distinct fail-closed exception class.
        raise Unavailable() from None
