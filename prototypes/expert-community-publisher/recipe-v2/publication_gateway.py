"""V2 owner review and public read API. No endpoint accepts user media."""
from base64 import b64encode
from datetime import datetime, timedelta, timezone
from hashlib import sha256
from hmac import compare_digest
import json
import re
from unicodedata import category, normalize

from firestore_server import Timestamp, decode_fields, fields, native_erasure_operation_path, native_erasure_row_is_absent
from read_recipe_slot import read_owned_recipe_slot

ID = r"[0-9a-f]{64}"
UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
MAX_BYTES = 262144
BASE = "/v2/community/expert/"
OWNER = re.compile(BASE + r"jobs/([0-9a-f]{64})(?:/(review|publish|withdraw|hide|republish|acceptance-receipt))?")
SLOT = re.compile(BASE + r"slots/(10|[1-9])")
GUEST = re.compile(BASE + f"public/({ID})")
MIMES = {"image/png", "image/gif"}
REVIEW_LIFETIME = timedelta(minutes=15)


class Denied(Exception):
    pass


class Unavailable(Exception):
    pass


class Conflict(Exception):
    pass


def _read(db, paths, transaction=None, *, mask=None, native_writer_uid=None):
    names = [db.path(path) for path in paths]
    erasure = db.path("/".join(native_erasure_operation_path(native_writer_uid))) if native_writer_uid is not None else None
    if erasure is not None and transaction is None:
        raise Denied()
    body = {"documents": names + ([erasure] if erasure is not None else [])}
    if transaction is not None:
        body["transaction"] = transaction
    if mask is not None:
        body["mask"] = {"fieldPaths": mask}
    rows = db.request("batchGet", body)
    if erasure is not None and not native_erasure_row_is_absent(rows, erasure):
        raise Denied()
    observed = {
        row["found"]["name"]: decode_fields(row["found"].get("fields", {}))
        for row in rows if "found" in row
    }
    return [observed.get(name) for name in names]


def _public_image_metadata(record):
    digest = record.get("sha256")
    mime = record.get("mime")
    x, y = record.get("hotspotX"), record.get("hotspotY")
    if (mime not in MIMES or type(digest) is not str or not re.fullmatch(ID, digest)
            or type(x) not in (float, int) or type(y) not in (float, int)
            or not 0 <= x < 1 or not 0 <= y < 1):
        raise Unavailable()
    return {"mime": mime, "sha256": digest, "hotspotX": x, "hotspotY": y}


def _wire_image(record, *, binary=False):
    value = record.get("payload")
    metadata = _public_image_metadata(record)
    if (type(value) is not bytes or not 1 <= len(value) <= MAX_BYTES
            or not compare_digest(sha256(value).hexdigest(), metadata["sha256"])):
        raise Unavailable()
    if binary:
        return metadata["mime"], value
    return metadata | {"payloadBase64": b64encode(value).decode("ascii")}


def _recent_review(item, now):
    ts = item.get("createdAt")
    if not isinstance(ts, Timestamp):
        raise Unavailable()
    created = datetime.fromisoformat(ts.value.replace("Z", "+00:00"))
    if not created <= now < created + REVIEW_LIFETIME:
        raise Unavailable()


def _policy(community, expert, uid=None, *, public=False, write=False):
    community, expert = community or {}, expert or {}
    if community.get("enabled") is not True or expert.get("enabled") is not True:
        raise Unavailable()
    if public and community.get("publicReadEnabled") is not True:
        raise Unavailable()
    if write and community.get("writesEnabled") is not True:
        raise Denied()
    if uid is not None and expert.get("verifiedUsersEnabled") is not True:
        pilot = expert.get("pilotUids")
        if type(pilot) is not list or not 1 <= len(pilot) <= 10 or uid not in pilot:
            raise Denied()


def _owner_id(uid, job):
    owner = sha256(uid.encode()).hexdigest()
    return owner, f"{owner}-{job}"


def _visibility_path(owner):
    return f"communityAccountVisibility/{owner}"


def _marker_visible(db, owner_keys, txn):
    """Read exact trusted markers; an omitted/ambiguous RPC row is not absence."""
    names = {db.path(_visibility_path(owner)): owner for owner in owner_keys}
    if not names:
        return set()
    result = db.request("batchGet", {"documents": list(names), "transaction": txn,
                                    "mask": {"fieldPaths": ["state"]}})
    visible, observed = set(), set()
    for row in result:
        doc = row.get("found")
        if type(doc) is dict and "missing" not in row:
            name, permitted = doc.get("name"), doc.get("fields", {}).get("state") == {"stringValue": "visible"}
        elif "found" not in row and "missing" in row:
            name, permitted = row["missing"], True
        else:
            raise RuntimeError("invalid visibility response")
        if name not in names or name in observed:
            raise RuntimeError("unexpected visibility response")
        observed.add(name)
        if permitted:
            visible.add(names[name])
    if observed != names.keys():
        raise RuntimeError("incomplete visibility response")
    return visible


def _owner_key(record):
    key = record.get("ownerKey")
    return key if type(key) is str and re.fullmatch(ID, key) else None


def _owner_publication_visible(expert, record, visible):
    if not record or record.get("status") != "published":
        return False
    owner = _owner_key(record)
    if owner is not None:
        return owner in visible
    # Preserve genuinely old rows in compatibility mode. A malformed owner
    # key is not legacy. Strict attribution is only a verified rollout gate.
    return "ownerKey" not in record and expert.get("requireAttributedPublicMedia") is not True


def _guest_visible(expert, record, visible):
    # Native individual Hide leaves the canonical publication and receipt intact.
    # A genuinely omitted marker is legacy visible; null/unknown values deny.
    return (_owner_publication_visible(expert, record, visible)
            and record.get("publicationVisibility", "visible") == "visible")


def _read_snapshot(db, inspect):
    txn = db.request("beginTransaction", {"options": {"readOnly": {}}})["transaction"]
    try:
        return inspect(txn)
    finally:
        try:
            db.request("rollback", {"transaction": txn})
        except Exception:
            pass


def _slot_status(db, uid, slot, clock):
    c, e = _read(db, ("config/community", "config/expertRecipeQueue"))
    _policy(c, e, uid)
    try:
        job, _, _ = read_owned_recipe_slot(db, uid, slot, clock())
    except LookupError:
        raise Unavailable() from None
    try:
        state = _status(db, uid, job, False, clock)
    except Unavailable:
        state = {"status": "submitted"}
    return {"jobId": job, **state}


def _status(db, uid, job, review, clock):
    owner, identifier = _owner_id(uid, job)
    c, e, trusted, item = _read(db, ("config/community", "config/expertRecipeQueue",
                                   f"expertV2TrustedJobs/{identifier}", f"expertV2PrivateReviews/{identifier}"))
    _policy(c, e, uid)
    if not trusted or trusted.get("owner") != owner:
        raise Unavailable()
    state = trusted.get("status")
    if review:
        if state != "ready" or not item or item.get("ownerUid") != uid:
            raise Unavailable()
        _recent_review(item, clock())
        return {"status": "ready_for_review", **_wire_image(item)}
    if state == "published":
        if trusted.get("publicationWithdrawn") is True:
            return {"status": "withdrawn"}
        publication_id = trusted.get("publicationId")
        if type(publication_id) is not str or re.fullmatch(ID, publication_id) is None:
            raise Unavailable()
        def read_visibility(txn):
            media, = _read(db, (f"expertV2PublicMedia/{publication_id}",), txn,
                           mask=["status", "ownerKey", "publicationVisibility"])
            if not media or media.get("ownerKey") != owner or media.get("status") != "published":
                raise Unavailable()
            visible = media.get("publicationVisibility", "visible")
            if visible not in ("visible", "hidden"):
                raise Unavailable()
            result = {"status": "hidden" if visible == "hidden" else "published", "id": publication_id}
            if (e.get("individualVisibilityEnabled") is True and c.get("writesEnabled") is True
                    and owner in _marker_visible(db, [owner], txn)):
                result["individualVisibilityEnabled"] = True
            return result
        if e.get("individualVisibilityEnabled") is True:
            return _read_snapshot(db, read_visibility)
        return {"status": "published", "id": publication_id}
    if state == "claimed":
        lease = trusted.get("expiresAt")
        if type(lease) is not int or lease <= int(clock().timestamp()):
            return {"status": "waiting_for_retry"}
    if state not in ("queued", "claimed", "ready"):
        raise Unavailable()
    if state == "ready":
        try:
            _recent_review(item or {}, clock())
        except Unavailable:
            return {"status": "expired"}
    return {"status": {"queued": "queued", "claimed": "rendering", "ready": "ready_for_review"}[state]}


def _acceptance_receipt(db, uid, job):
    owner, identifier = _owner_id(uid, job)
    c, pilot, state = _read(db, ("config/community", "config/expertRecipeQueue",
                                 f"expertV2TrustedJobs/{identifier}"),
                            mask=["enabled", "pilotName", "pilotUids", "owner", "status",
                                  "provider", "generation", "reviewSha256"])
    _policy(c, pilot, uid)
    if (pilot.get("pilotName") != "synthetic-pointify-e2e"
            or pilot.get("pilotUids") != [uid] or not state
            or state.get("owner") != owner or state.get("status") not in ("ready", "published")):
        raise Unavailable()
    provider, generation, digest = (state.get(k) for k in ("provider", "generation", "reviewSha256"))
    if (type(generation) is not int or (provider, generation) not in
            (("primary", 1), ("backup", 1), ("backup", 2))
            or type(digest) is not str or re.fullmatch(ID, digest) is None):
        raise Unavailable()
    # Generation 2 can only be committed after a persisted primary lease expires.
    return {"jobId": job, "provider": provider, "renderer": {"primary":"vercel", "backup":"render"}[provider],
            "generation": generation, "reviewSha256": digest,
            "priorPrimaryOutcome": "lease_expired" if generation == 2 else None}


def _expert_delivery_path(publication):
    return "expertGalleryDelivery", publication


def _expert_delivery_row(row, publication):
    if row is None:
        return None
    record = row.fields
    if (type(record) is not dict or set(record) != {"schema", "publication", "visibility", "state"}
            or type(record["schema"]) is not int or record["schema"] != 1 or record["publication"] != publication
            or record["visibility"] not in ("current", "hidden", "retired") or record["state"] not in ("pending", "accepted")):
        raise Unavailable()
    return record


def _prepare_expert_delivery(db, tx, publication, *, retired=False, item_visibility=None):
    client = db.client
    path = _expert_delivery_path(publication)
    (before,) = client.read(tx, path, require_complete=True)
    prior = _expert_delivery_row(before, publication)
    prior_visibility = prior["visibility"] if prior is not None else None
    if item_visibility is None:
        if prior is not None and (not retired or prior_visibility not in ("current", "hidden")):
            raise Unavailable()
        next_visibility = "retired" if retired else "current"
    else:
        if retired or item_visibility not in ("visible", "hidden"):
            raise ValueError("invalid delivery transition")
        next_visibility = "current" if item_visibility == "visible" else "hidden"
        expected_prior = "hidden" if item_visibility == "visible" else "current"
        if prior_visibility not in (None, expected_prior):
            raise Unavailable()
    record = {"schema": 1, "publication": publication, "visibility": next_visibility, "state": "pending"}
    return client.write(path, record, exists=False if before is None else None,
                        version=before.version if before is not None else None)


def _attempt_expert_delivery(db, uid, job, dispatch):
    # The only request input remains the existing verified-owner job selector.
    # This transport needs no token/uid/job/media fields in the GitHub payload.
    if not callable(dispatch):
        return
    owner, identifier = _owner_id(uid, job)
    publication = sha256(identifier.encode()).hexdigest()
    path = _expert_delivery_path(publication)
    try:
        client = db.client

        def observed(tx):
            pending, state, media = client.read(
                tx, path, ("expertV2TrustedJobs", identifier), ("expertV2PublicMedia", publication),
                require_complete=True,
            )
            row = _expert_delivery_row(pending, publication)
            if row is None:
                return None, []  # Do not backfill an old publication on a no-op retry.
            if (state is None or media is None or state.fields.get("owner") != owner
                    or state.fields.get("status") != "published" or state.fields.get("publicationId") != publication
                    or media.fields.get("ownerKey") != owner):
                raise Unavailable()
            if row["visibility"] == "retired":
                if state.fields.get("publicationWithdrawn") is not True or media.fields != {
                    "status": "withdrawn", "ownerKey": owner,
                }:
                    raise Unavailable()
            else:
                expected = "hidden" if row["visibility"] == "hidden" else "visible"
                if (state.fields.get("publicationWithdrawn") is True or media.fields.get("status") != "published"
                        or media.fields.get("publicationVisibility", "visible") != expected):
                    raise Unavailable()
            return pending, []

        chosen = client.transact(observed, read_only=True)
        if chosen is None or chosen.fields["state"] == "accepted":
            return
        selector = sha256(("pointify-expert-gallery-wake-v1\n" + publication).encode("ascii")).hexdigest()
        if dispatch({"kind": "expert-event", "stableId": selector}) is not True:
            return

        def acknowledge(tx):
            current, _ = observed(tx)
            if current is None or current.version != chosen.version or current.fields != chosen.fields:
                return None, []
            return None, [client.write(path, current.fields | {"state": "accepted"}, version=chosen.version)]

        client.transact(acknowledge)
    except Exception:
        # The existing authorized retry may attempt a still-pending wake. A
        # network response is not proof of GitHub publication, and no details log.
        return


def _publish(db, uid, job, reviewed, clock, *, creator_enrollment=False, gallery_delivery=False,
             artwork_title=None):
    if artwork_title is not None and (not creator_enrollment or not gallery_delivery):
        raise Unavailable()
    owner, identifier = _owner_id(uid, job)
    doc_id = sha256(identifier.encode()).hexdigest()
    paths = ("config/community", "config/expertRecipeQueue", f"expertV2TrustedJobs/{identifier}",
             f"expertV2PrivateReviews/{identifier}", f"expertV2PublicMedia/{doc_id}",
             f"expertV2PublicationCounts/{owner}", "expertV2PublicFeed/recent")
    txn = db.request("beginTransaction", {})["transaction"]
    committed = False
    try:
        c, e, state, item, public, count, feed = _read(db, paths, txn, native_writer_uid=uid)
        _policy(c, e, uid, write=True)
        if owner not in _marker_visible(db, [owner], txn):
            raise Denied()
        if not state or state.get("owner") != owner:
            raise Unavailable()
        if state.get("status") == "published" and public:
            if not _owner_publication_visible(e, public, {owner}):
                raise Conflict()
            if (not compare_digest(public.get("sha256", ""), reviewed)
                    or (artwork_title is not None and public.get("publicArtworkTitle") != artwork_title)):
                raise Conflict()
            return doc_id
        if state.get("status") != "ready" or not item or item.get("ownerUid") != uid or public:
            raise Conflict()
        _recent_review(item, clock())
        if (not compare_digest(state.get("reviewSha256", ""), reviewed)
                or not compare_digest(_wire_image(item)["sha256"], reviewed)):
            raise Conflict()
        # This is an Expert-only count. Existing vector publications are preserved;
        # the combined owner count must be reconciled before applying a combined live cap.
        total = (count or {}).get("active", 0)
        if type(total) is not int or not 0 <= total < 100:
            raise Conflict()
        recent = (feed or {}).get("ids", [])
        if type(recent) is not list or len(recent) > 20 or any(
                type(x) is not str or re.fullmatch(ID, x) is None for x in recent):
            raise Conflict()
        reply = {key: item[key] for key in ("payload", "sha256", "mime", "hotspotX", "hotspotY")}
        reply["status"] = "published"
        reply["ownerKey"] = owner
        def write(path, record, create=False):
            result = {"update": {"name": db.path(path), "fields": fields(record)}}
            if create:
                result["currentDocument"] = {"exists": False}
            return result
        creator_writes = []
        if creator_enrollment is True:
            from creator_portfolio_enrollment import capture_creator_enrollment
            creator, creator_writes = capture_creator_enrollment(
                db.client, txn, uid=uid, verified_publication_origin=item.get("createdAt"),
            )
        if creator_enrollment is True:
            reply.update(publicCreatorHandle=creator.public_name, publicCreditGeneration=creator.generation)
        if artwork_title is not None:
            reply["publicArtworkTitle"] = artwork_title
        writes = [
            write(paths[2], state | {"status": "published", "publicationId": doc_id}),
            write(paths[4], reply, True),
            write(paths[5], {"active": total + 1}),
            write(paths[6], {"ids": ([doc_id] + [x for x in recent if x != doc_id])[:20]}),
            *creator_writes,
        ]
        if gallery_delivery:
            writes[1]["updateTransforms"] = [{"fieldPath": "publishedAt", "setToServerValue": "REQUEST_TIME"}]
            writes.append(_prepare_expert_delivery(db, txn, doc_id, retired=False))
        db.request("commit", {"transaction": txn, "writes": writes})
        committed = True
        return doc_id
    finally:
        if not committed:
            try:
                db.request("rollback", {"transaction": txn})
            except Exception:
                pass


def _withdraw(db, uid, job, *, gallery_delivery=False):
    """Remove one owned public item. Retain a private tombstone to make retries idempotent."""
    owner, identifier = _owner_id(uid, job)
    public_id = sha256(identifier.encode()).hexdigest()
    paths = ("config/community", "config/expertRecipeQueue",
             f"expertV2TrustedJobs/{identifier}", f"expertV2PublicMedia/{public_id}",
             f"expertV2PublicationCounts/{owner}", "expertV2PublicFeed/recent")
    txn = db.request("beginTransaction", {})["transaction"]
    committed = False
    try:
        community, expert, state, public, count, feed = _read(db, paths, txn)
        # User withdrawal must not depend on guest visibility or accepting new publications.
        _policy(community, expert, uid)
        if (not state or state.get("owner") != owner or state.get("status") != "published"
                or state.get("publicationId") != public_id):
            raise Unavailable()
        if state.get("publicationWithdrawn") is True:
            if public != {"status": "withdrawn", "ownerKey": owner}:
                raise Conflict()
            return
        if not public or public.get("status") != "published" or _owner_key(public) != owner:
            raise Conflict()
        active = (count or {}).get("active")
        ids = (feed or {}).get("ids", [])
        if (type(active) is not int or not 1 <= active <= 100 or type(ids) is not list or len(ids) > 20
                or any(type(value) is not str or re.fullmatch(ID, value) is None for value in ids)
                or len(set(ids)) != len(ids)):
            raise Conflict()

        def update(path, record):
            return {"update": {"name": db.path(path), "fields": fields(record)}}

        writes = [update(paths[2], state | {"publicationWithdrawn": True}),
                  update(paths[3], {"status": "withdrawn", "ownerKey": owner}),
                  update(paths[4], count | {"active": active - 1})]
        if public_id in ids:
            writes.append(update(paths[5], feed | {"ids": [item for item in ids if item != public_id]}))
        if gallery_delivery:
            writes.append(_prepare_expert_delivery(db, txn, public_id, retired=True))
        db.request("commit", {"transaction": txn, "writes": writes})
        committed = True
    finally:
        if not committed:
            try:
                db.request("rollback", {"transaction": txn})
            except Exception:
                pass


def _change_publication_visibility(db, uid, job, *, visible, gallery_delivery):
    owner, identifier = _owner_id(uid, job)
    publication_id = sha256(identifier.encode()).hexdigest()
    trusted_path = ("expertV2TrustedJobs", identifier)
    media_path = ("expertV2PublicMedia", publication_id)
    feed_path = ("expertV2PublicFeed", "recent")
    target = "visible" if visible else "hidden"
    result = {"status": "published" if visible else "hidden", "id": publication_id}
    client = db.client

    def change(tx):
        community, expert = _read(db, ("config/community", "config/expertRecipeQueue"), tx)
        _policy(community, expert, uid, write=True)
        if not gallery_delivery or expert.get("individualVisibilityEnabled") is not True:
            raise Unavailable()
        if owner not in _marker_visible(db, [owner], tx):
            raise Denied()
        erased, trusted, media, feed = client.read(
            tx, native_erasure_operation_path(uid), trusted_path, media_path, feed_path,
            mask=("owner", "ownerKey", "status", "publicationWithdrawn", "publicationId",
                  "sha256", "reviewSha256", "publicationVisibility", "ids"),
            require_complete=True,
        )
        if erased is not None:
            raise Denied()
        state = trusted.fields if trusted else {}
        item = media.fields if media else {}
        digest = item.get("sha256")
        if (state.get("owner") != owner or state.get("status") != "published"
                or state.get("publicationWithdrawn") is True or state.get("publicationId") != publication_id
                or item.get("ownerKey") != owner or item.get("status") != "published"
                or type(digest) is not str or re.fullmatch(ID, digest) is None
                or state.get("reviewSha256") != digest):
            raise Unavailable()
        current = item.get("publicationVisibility", "visible")
        if current not in ("visible", "hidden"):
            raise Conflict()
        if current == target:
            return result, []
        changed = client.write(media_path, {"publicationVisibility": target}, version=media.version)
        changed["updateMask"] = {"fieldPaths": ["publicationVisibility"]}
        writes = [changed]
        if visible:
            recent = feed.fields.get("ids", []) if feed else []
            if (type(recent) is not list or len(recent) > 20
                    or any(type(item) is not str or re.fullmatch(ID, item) is None for item in recent)
                    or len(set(recent)) != len(recent)):
                raise Conflict()
            if publication_id not in recent:
                ids = {"ids": ([publication_id] + recent)[:20]}
                change_feed = client.write(feed_path, ids, version=feed.version if feed else None,
                                           exists=False if feed is None else None)
                change_feed["updateMask"] = {"fieldPaths": ["ids"]}
                writes.append(change_feed)
        writes.append(_prepare_expert_delivery(db, tx, publication_id, item_visibility=target))
        return result, writes

    return client.transact(change)


def _guest(db, identifier):
    def inspect(txn):
        c, e, public = _read(db, ("config/community", "config/expertRecipeQueue",
                                  f"expertV2PublicMedia/{identifier}"), txn)
        _policy(c, e, public=True)
        key = _owner_key(public) if public else None
        visible = _marker_visible(db, [key] if key is not None else [], txn)
        if not _guest_visible(e, public, visible):
            raise Unavailable()
        return _wire_image(public, binary=True)
    return _read_snapshot(db, inspect)


def _eligible_profile_avatar(db, txn, uid, publication_id, reviewed_digest):
    """Validate a trusted profile UID's exact selected Expert PNG in the caller's transaction.

    The future selection writer must derive uid from verified authentication.
    The future public reader must use its authoritative profile owner, never an
    owner hint supplied by a viewer. This helper neither grants nor persists opt-in.
    """
    if (txn is None or type(uid) is not str or UID.fullmatch(uid) is None
            or type(publication_id) is not str or re.fullmatch(ID, publication_id) is None
            or type(reviewed_digest) is not str or re.fullmatch(ID, reviewed_digest) is None):
        raise Unavailable()
    owner = sha256(uid.encode()).hexdigest()
    try:
        c, e, public = _read(
            db, ("config/community", "config/expertRecipeQueue", f"expertV2PublicMedia/{publication_id}"),
            txn, native_writer_uid=uid,
        )
    except Denied:
        raise Unavailable() from None
    _policy(c, e, public=True)
    if not public or _owner_key(public) != owner or public.get("mime") != "image/png":
        raise Unavailable()
    if not _guest_visible(e, public, _marker_visible(db, [owner], txn)):
        raise Unavailable()
    if not compare_digest(_public_image_metadata(public)["sha256"], reviewed_digest):
        raise Unavailable()
    return _wire_image(public, binary=True)


def _feed(db):
    def inspect(txn):
        c, e, index = _read(db, ("config/community", "config/expertRecipeQueue",
                                 "expertV2PublicFeed/recent"), txn)
        _policy(c, e, public=True)
        ids = (index or {}).get("ids", [])
        if (type(ids) is not list or len(ids) > 20 or any(
                type(value) is not str or not re.fullmatch(ID, value) for value in ids)
                or len(set(ids)) != len(ids)):
            raise Unavailable()
        if not ids:
            return {"items": []}
        # Bounded metadata only; ownerKey is never serialized into the feed.
        metadata = _read(db, tuple(f"expertV2PublicMedia/{identifier}" for identifier in ids), txn,
                         mask=["status", "mime", "sha256", "hotspotX", "hotspotY", "ownerKey",
                               "publicationVisibility"])
        keys = sorted({key for record in metadata if record and (key := _owner_key(record)) is not None})
        visible = _marker_visible(db, keys, txn)
        return {"items": [{"id": identifier} | _public_image_metadata(record)
                          for identifier, record in zip(ids, metadata, strict=True)
                          if _guest_visible(e, record, visible)]}
    return _read_snapshot(db, inspect)


def _principal(env, verify):
    auth = env.get("HTTP_AUTHORIZATION", "")
    if type(auth) is not str or not auth.startswith("Bearer ") or not 1 <= len(auth) - 7 <= 8192:
        raise Denied()
    try:
        claims = verify(auth[7:])
    except Exception:
        raise Denied() from None
    uid = claims.get("uid") if type(claims) is dict else None
    if type(uid) is not str or UID.fullmatch(uid) is None or claims.get("email_verified") is not True:
        raise Denied()
    return uid


def _public_artwork_title(value):
    if type(value) is not str or not 1 <= len(value) <= 60 or value != value.strip():
        raise ValueError()
    if normalize("NFC", value) != value or any(category(char).startswith("C") for char in value):
        raise ValueError()
    return value


def _confirmation(env):
    length = int(env.get("CONTENT_LENGTH", "0"))
    if env.get("CONTENT_TYPE", "").split(";", 1)[0] != "application/json" or not 1 <= length <= 512:
        raise ValueError()
    def unique(pairs):
        data = dict(pairs)
        if len(data) != len(pairs):
            raise ValueError()
        return data
    data = json.loads(env["wsgi.input"].read(length), object_pairs_hook=unique)
    old = {"confirmed", "reviewedSha256"}
    if (type(data) is not dict or set(data) not in (old, old | {"publicArtworkTitle"})
            or data["confirmed"] is not True or type(data["reviewedSha256"]) is not str
            or re.fullmatch(ID, data["reviewedSha256"]) is None):
        raise ValueError()
    title = _public_artwork_title(data["publicArtworkTitle"]) if "publicArtworkTitle" in data else None
    return data["reviewedSha256"], title


def _owner_catalog_request(env):
    if env.get("HTTP_TRANSFER_ENCODING") or env.get("QUERY_STRING"):
        raise ValueError()
    length = int(env.get("CONTENT_LENGTH", "0"))
    if env.get("CONTENT_TYPE", "").split(";", 1)[0] != "application/json" or not 1 <= length <= 128:
        raise ValueError()

    def unique(pairs):
        data = dict(pairs)
        if len(data) != len(pairs):
            raise ValueError()
        return data

    raw = env["wsgi.input"].read(length)
    if len(raw) != length:
        raise ValueError()
    data = json.loads(raw, object_pairs_hook=unique)
    if (type(data) is not dict or not set(data) <= {"limit", "cursor", "includeCredit"}
            or type(data.get("includeCredit", False)) is not bool):
        raise ValueError()
    return {"limit": data.get("limit", 10), "after": data.get("cursor"),
            "include_credit": data.get("includeCredit", False)}


def _avatar_request(env):
    if env.get("HTTP_TRANSFER_ENCODING") or env.get("QUERY_STRING"):
        raise ValueError()
    length = int(env.get("CONTENT_LENGTH", "0"))
    if env.get("CONTENT_TYPE") != "application/json" or not 1 <= length <= 256:
        raise ValueError()
    def unique(pairs):
        result = dict(pairs)
        if len(result) != len(pairs):
            raise ValueError()
        return result
    raw = env["wsgi.input"].read(length)
    if len(raw) != length:
        raise ValueError()
    return json.loads(raw, object_pairs_hook=unique)


def make_publication_wsgi(db, verify_firebase, clock=lambda: datetime.now(timezone.utc), *, creator_enrollment=False,
                          post_commit_dispatch=None, post_commit_image_projection=None, owner_recipe_catalog=False,
                          profile_avatar=False):
    """verify_firebase must validate project, issuer, timestamp and signature, never decode-only."""
    if post_commit_dispatch is not None and not callable(post_commit_dispatch):
        raise ValueError("Expert wake sender unavailable")
    if post_commit_image_projection is not None and not callable(post_commit_image_projection):
        raise ValueError("Expert image projection unavailable")
    gallery_delivery = post_commit_dispatch is not None
    def app(env, start):
        path, method = env.get("PATH_INFO", ""), env.get("REQUEST_METHOD")
        status, mime = "200 OK", "application/json"
        try:
            owner = OWNER.fullmatch(path)
            guest = GUEST.fullmatch(path)
            slot = SLOT.fullmatch(path)
            if guest and method == "GET":
                mime, body = _guest(db, guest[1])
            elif path == BASE + "catalog" and method == "GET":
                body = json.dumps(_feed(db)).encode()
            elif profile_avatar is True and path == BASE + "profile-avatar" and method == "POST":
                from public_profile_avatar import select_avatar
                actor = _principal(env, verify_firebase)
                body = json.dumps(select_avatar(db, actor, _avatar_request(env))).encode()
            elif (profile_avatar is True and method == "GET"
                  and (durable := re.fullmatch(BASE + r"profile-avatar/durable/(10|[1-9])/review", path))):
                from public_profile_avatar import review_durable_avatar
                if (env.get("CONTENT_LENGTH") not in (None, "", "0")
                        or env.get("HTTP_TRANSFER_ENCODING") or env.get("QUERY_STRING")):
                    raise ValueError()
                mime, body = review_durable_avatar(db, _principal(env, verify_firebase), durable[1])
            elif profile_avatar is True and path.startswith(BASE + "profile-avatar/") and method == "GET":
                from public_profile_avatar import public_avatar
                if (env.get("CONTENT_LENGTH") not in (None, "", "0")
                        or env.get("HTTP_TRANSFER_ENCODING") or env.get("QUERY_STRING")):
                    raise ValueError()
                mime, body = public_avatar(db, path[len(BASE + "profile-avatar/"):])
            elif owner_recipe_catalog is True and path == BASE + "my-catalog" and method == "POST":
                from owner_recipe_catalog import page_owned_recipe_publications
                actor = _principal(env, verify_firebase)
                body = json.dumps(page_owned_recipe_publications(db, actor, **_owner_catalog_request(env))).encode()
            elif slot and method == "GET":
                actor = _principal(env, verify_firebase)
                body = json.dumps(_slot_status(db, actor, int(slot[1]), clock)).encode()
            elif owner and method == ("POST" if owner[2] in ("publish", "withdraw", "hide", "republish") else "GET"):
                actor = _principal(env, verify_firebase)
                if owner[2] == "acceptance-receipt":
                    result = _acceptance_receipt(db, actor, owner[1])
                elif owner[2] in ("hide", "republish"):
                    if (env.get("CONTENT_LENGTH") not in (None, "", "0")
                            or env.get("HTTP_TRANSFER_ENCODING") or env.get("QUERY_STRING")):
                        raise ValueError()
                    result = _change_publication_visibility(
                        db, actor, owner[1], visible=owner[2] == "republish", gallery_delivery=gallery_delivery,
                    )
                    _attempt_expert_delivery(db, actor, owner[1], post_commit_dispatch)
                elif owner[2] == "withdraw":
                    if (env.get("CONTENT_LENGTH") not in (None, "", "0")
                            or env.get("HTTP_TRANSFER_ENCODING") or env.get("QUERY_STRING")):
                        raise ValueError()
                    _withdraw(db, actor, owner[1], gallery_delivery=gallery_delivery)
                    _attempt_expert_delivery(db, actor, owner[1], post_commit_dispatch)
                    result = {"status": "withdrawn", "jobId": owner[1]}
                elif method == "POST":
                    reviewed, artwork_title = _confirmation(env)
                    ident = _publish(db, actor, owner[1], reviewed, clock,
                                     creator_enrollment=creator_enrollment, gallery_delivery=gallery_delivery,
                                     artwork_title=artwork_title)
                    # Reconcile only after this verified owner/digest transaction; replay is idempotent.
                    if post_commit_image_projection is not None:
                        post_commit_image_projection(ident, reviewed)
                    _attempt_expert_delivery(db, actor, owner[1], post_commit_dispatch)
                    result = {"status": "published", "id": ident}
                else:
                    result = _status(db, actor, owner[1], owner[2] == "review", clock)
                body = json.dumps(result).encode()
            else:
                raise Unavailable()
        except Denied:
            status, body = "403 Forbidden", b'{"status":"forbidden"}'
        except Unavailable:
            status, body = "404 Not Found", b'{"status":"not_found"}'
        except Conflict:
            status, body = "409 Conflict", b'{"status":"invalid_state"}'
        except (ValueError, KeyError, TypeError):
            status, body = "400 Bad Request", b'{"status":"invalid_request"}'
        except Exception:
            status, body = "503 Service Unavailable", b'{"status":"unavailable"}'
        start(status, [("Content-Type", mime), ("Content-Length", str(len(body))),
                       ("Cache-Control", "no-store"), ("X-Content-Type-Options", "nosniff")])
        return [body]
    return app
