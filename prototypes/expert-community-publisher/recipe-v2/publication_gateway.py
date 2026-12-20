"""V2 owner review and public read API. No endpoint accepts user media."""
from base64 import b64encode
from datetime import datetime, timedelta, timezone
from hashlib import sha256
from hmac import compare_digest
import json
import re
from secrets import token_hex

from firestore_server import Timestamp, decode_fields, fields
from read_recipe_slot import read_owned_recipe_slot

ID = r"[0-9a-f]{64}"
UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
MAX_BYTES = 262144
BASE = "/v2/community/expert/"
OWNER = re.compile(BASE + r"jobs/([0-9a-f]{64})(?:/(review|publish|withdraw|acceptance-receipt))?")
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


def _read(db, paths, transaction=None, *, mask=None):
    names = [db.path(path) for path in paths]
    body = {"documents": names}
    if transaction is not None:
        body["transaction"] = transaction
    if mask is not None:
        body["mask"] = {"fieldPaths": mask}
    rows = db.request("batchGet", body)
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


def _guest_visible(expert, record, visible):
    if not record or record.get("status") != "published":
        return False
    owner = _owner_key(record)
    if owner is not None:
        return owner in visible
    # Preserve genuinely old rows in compatibility mode. A malformed owner
    # key is not legacy. Strict attribution is only a verified rollout gate.
    return "ownerKey" not in record and expert.get("requireAttributedPublicMedia") is not True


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
        return {"status": "published", "id": trusted["publicationId"]}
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


def _operation_reads(db, txn, *paths, mask=None):
    names = [db.path(path) for path in paths]
    payload = {"documents": names, "transaction": txn}
    if mask is not None:
        payload["mask"] = {"fieldPaths": mask}
    rows = db.request("batchGet", payload)
    found = {}
    if type(rows) is not list or len(rows) != len(names):
        raise Unavailable()
    for row in rows:
        if not row.get("readTime") or ("found" in row) == ("missing" in row):
            raise Unavailable()
        doc = row.get("found")
        name = doc["name"] if doc is not None else row["missing"]
        if name not in names or name in found:
            raise Unavailable()
        found[name] = None if doc is None else (decode_fields(doc.get("fields", {})), doc["updateTime"])
    return [found[name] for name in names]


def _operation_generation(db, txn, uid, owner):
    collection = "communityAccountErasureOperations"
    # Same canonical key as the existing native account-erasure intake.
    key = sha256(("pointify-preview-erasure:" + uid).encode("ascii")).hexdigest()
    paths = (f"communityAccountErasureAccountGenerations/{uid}",
             f"{collection}/{key}", f"{collection}/{key.upper()}",
             f"communityAccountErasureOwnerFences/{key}", f"communityAccountErasureOwnerFences/{key.upper()}",
             f"communityVectorAccountVisibility/{uid}", f"communityVectorOwnerVisibility/{uid}",
             _visibility_path(owner))
    generation, *markers = _operation_reads(db, txn, *paths)
    if not generation or any(row is not None for row in markers[:4]):
        raise Denied()
    if any(row is not None and row[0].get("state") != "visible" for row in markers[4:]):
        raise Denied()
    created = generation[0].get("createdAtMs")
    if type(created) is not int or created <= 0:
        raise Denied()
    return created


def _publish_intent(db, txn, uid, owner, public_id, reviewed, expected=None):
    generation = _operation_generation(db, txn, uid, owner)
    key = sha256(f"pointify-gallery-publish-intent-v1:{public_id}:{generation}".encode("ascii")).hexdigest()
    binding_path = f"communityGalleryOperationBindings/{key}"
    row, = _operation_reads(db, txn, binding_path)
    if row is None:
        if expected is not None:
            raise Denied()
        operation = token_hex(32)
    else:
        operation = row[0].get("operationId")
        if type(operation) is not str or not re.fullmatch(ID, operation) or (expected is not None and operation != expected):
            raise Denied()
    binding = {"schema": 1, "operationId": operation, "publicationId": public_id,
               "authGeneration": generation, "reviewDigest": reviewed}
    if row is not None and row[0] != binding:
        raise Denied()
    scope = sha256(f"pointify-gallery-operation-generation-v1:{operation}:{generation}".encode("ascii")).hexdigest()
    receipt = {"schema": 1, "operationId": operation, "action": "publish", "generation": scope,
               "state": "requested", "readyRevision": None}
    receipt_path = f"communityGalleryOperations/{operation}"
    saved, = _operation_reads(db, txn, receipt_path)
    if (row is None) != (saved is None) or (saved is not None and saved[0] != receipt):
        raise Denied()
    return operation, (binding_path, binding) if row is None else None, receipt_path, receipt, saved


def _operation_create(db, path, value):
    return {"update": {"name": db.path(path), "fields": fields(value)},
            "currentDocument": {"exists": False}}


def _gallery_authority_writes(db, tx, uid, media_id, digest, operation, generation, revision, action):
    """Create an exact private reverse link and advance only this cursor's current pointer."""
    auth_path = f"communityGalleryOperationAuthority/{operation}"
    ptr_path = f"communityGalleryMutationCurrent/{media_id}"
    authority, current = _operation_reads(db, tx, auth_path, ptr_path)
    if authority is not None:
        raise Conflict()
    receipt, = _operation_reads(db, tx, f"communityGalleryOperations/{operation}")
    if receipt is None or receipt[0].get("operationId") != operation or receipt[0].get("state") != "requested":
        raise Conflict()
    opaque_generation = receipt[0].get("generation")
    if not isinstance(opaque_generation, str) or not re.fullmatch(ID, opaque_generation):
        raise Conflict()
    pointer = {"schema": 1, "operationId": operation, "generation": opaque_generation,
               "readyRevision": revision}
    reverse = pointer | {"action": action, "ownerUid": uid, "authGeneration": generation,
                         "publicationId": media_id, "digest": digest}
    if current is None:
        advance = _operation_create(db, ptr_path, pointer)
    else:
        prior = current[0]
        if (type(prior.get("schema")) is not int or prior["schema"] != 1
                or set(prior) != set(pointer) or prior["operationId"] == operation):
            raise Conflict()
        advance = _exact_update(db, ptr_path, pointer, current[1])
    return [_operation_create(db, auth_path, reverse), advance]


def _exact_update(db, path, fields_value, version, *, mask=None):
    write = {"update": {"name": db.path(path), "fields": fields(fields_value)},
             "currentDocument": {"updateTime": version}}
    if mask is not None:
        write["updateMask"] = {"fieldPaths": mask}
    return write


def _publish(db, uid, job, reviewed, clock, *, wake_operation=None, expected_operation=None):
    owner, identifier = _owner_id(uid, job)
    doc_id = sha256(identifier.encode()).hexdigest()
    paths = ("config/community", "config/expertRecipeQueue", f"expertV2TrustedJobs/{identifier}",
             f"expertV2PrivateReviews/{identifier}", f"expertV2PublicMedia/{doc_id}",
             f"expertV2PublicationCounts/{owner}", "expertV2PublicFeed/recent")
    txn = db.request("beginTransaction", {})["transaction"]
    committed = False
    try:
        c, e, state, item, public, count, feed = _read(db, paths, txn)
        _policy(c, e, uid, write=True)
        if owner not in _marker_visible(db, [owner], txn):
            raise Denied()
        if not state or state.get("owner") != owner:
            raise Unavailable()
        if state.get("status") == "published" and public:
            if not _guest_visible(e, public, {owner}):
                raise Conflict()
            if not compare_digest(public.get("sha256", ""), reviewed):
                raise Conflict()
            return doc_id
        if state.get("status") != "ready" or not item or item.get("ownerUid") != uid or public:
            raise Conflict()
        now = clock()
        _recent_review(item, now)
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
        ready_write = None
        authority_writes = []
        if wake_operation is not None and item["mime"] == "image/png":
            if c.get("publicReadEnabled") is not True:
                raise Denied()
            from expert_media_ingest import Reject, _verify_actual

            try:
                _verify_actual(item["payload"], "image/png")
            except Reject:
                raise Unavailable() from None
            operation, new_binding, receipt_path, receipt, saved = _publish_intent(
                db, txn, uid, owner, doc_id, reviewed, expected=expected_operation
            )
            if expected_operation is None:
                if new_binding is not None:
                    db.request("commit", {"transaction": txn, "writes": [
                        _operation_create(db, *new_binding), _operation_create(db, receipt_path, receipt),
                    ]})
                else:
                    db.request("rollback", {"transaction": txn})
                committed = True
                # First commit wakes GitHub while the trusted final transaction continues.
                wake_operation(operation, early=True)
                return _publish(db, uid, job, reviewed, clock,
                                expected_operation=operation, wake_operation=wake_operation)
            utc = now.astimezone(timezone.utc)
            since_epoch = utc - datetime(1970, 1, 1, tzinfo=timezone.utc)
            micros = (since_epoch.days * 86400 + since_epoch.seconds) * 1_000_000 + since_epoch.microseconds
            revision = str(micros)
            if saved is None or not re.fullmatch(r"[1-9][0-9]{0,15}", revision):
                raise Unavailable()
            ready_write = {"update": {"name": db.path(receipt_path),
                                      "fields": fields(receipt | {"state": "ready", "readyRevision": revision})},
                           "currentDocument": {"updateTime": saved[1]}}
            generation = _operation_generation(db, txn, uid, owner)
            authority_writes = _gallery_authority_writes(db, txn, uid, doc_id, reviewed,
                                                         operation, generation, revision, "publish")
        reply = {key: item[key] for key in ("payload", "sha256", "mime", "hotspotX", "hotspotY")}
        reply["status"] = "published"
        reply["ownerKey"] = owner
        if ready_write is not None:
            reply["publishedAt"] = Timestamp(now.astimezone(timezone.utc).isoformat(timespec="microseconds").replace("+00:00", "Z"))
        def write(path, record, create=False):
            result = {"update": {"name": db.path(path), "fields": fields(record)}}
            if create:
                result["currentDocument"] = {"exists": False}
            return result
        db.request("commit", {"transaction": txn, "writes": [
            write(paths[2], state | {"status": "published", "publicationId": doc_id}),
            write(paths[4], reply, True),
            write(paths[5], {"active": total + 1}),
            write(paths[6], {"ids": ([doc_id] + [x for x in recent if x != doc_id])[:20]}),
            *([ready_write] if ready_write is not None else []),
            *authority_writes,
        ]})
        committed = True
        if ready_write is not None:
            wake_operation(operation, early=False)
        return doc_id
    finally:
        if not committed:
            try:
                db.request("rollback", {"transaction": txn})
            except Exception:
                pass


def _withdraw(db, uid, job):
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
        db.request("commit", {"transaction": txn, "writes": writes})
        committed = True
    finally:
        if not committed:
            try:
                db.request("rollback", {"transaction": txn})
            except Exception:
                pass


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
                         mask=["status", "mime", "sha256", "hotspotX", "hotspotY", "ownerKey"])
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


def _confirmation(env):
    length = int(env.get("CONTENT_LENGTH", "0"))
    if env.get("CONTENT_TYPE", "").split(";", 1)[0] != "application/json" or not 1 <= length <= 192:
        raise ValueError()
    def unique(pairs):
        data = dict(pairs)
        if len(data) != len(pairs):
            raise ValueError()
        return data
    data = json.loads(env["wsgi.input"].read(length), object_pairs_hook=unique)
    if (type(data) is not dict or data.keys() != {"confirmed", "reviewedSha256"}
            or data["confirmed"] is not True or type(data["reviewedSha256"]) is not str
            or re.fullmatch(ID, data["reviewedSha256"]) is None):
        raise ValueError()
    return data["reviewedSha256"]


def make_publication_wsgi(db, verify_firebase, clock=lambda: datetime.now(timezone.utc), *, wake_operation=None):
    """verify_firebase must validate project, issuer, timestamp and signature, never decode-only."""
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
            elif slot and method == "GET":
                actor = _principal(env, verify_firebase)
                body = json.dumps(_slot_status(db, actor, int(slot[1]), clock)).encode()
            elif owner and method == ("POST" if owner[2] in ("publish", "withdraw") else "GET"):
                actor = _principal(env, verify_firebase)
                if owner[2] == "acceptance-receipt":
                    result = _acceptance_receipt(db, actor, owner[1])
                elif owner[2] == "withdraw":
                    if (env.get("CONTENT_LENGTH") not in (None, "", "0")
                            or env.get("HTTP_TRANSFER_ENCODING") or env.get("QUERY_STRING")):
                        raise ValueError()
                    _withdraw(db, actor, owner[1])
                    result = {"status": "withdrawn", "jobId": owner[1]}
                elif method == "POST":
                    result = {"status": "published", "id": _publish(
                        db, actor, owner[1], _confirmation(env), clock, wake_operation=wake_operation,
                    )}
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
