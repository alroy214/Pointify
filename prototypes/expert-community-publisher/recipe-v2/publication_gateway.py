"""V2 owner review and public read API. No endpoint accepts user media."""
from base64 import b64encode
from datetime import datetime, timedelta, timezone
from hashlib import sha256
from hmac import compare_digest
import json
import re

from firestore_server import Timestamp, decode_fields, fields, native_erasure_operation_path, native_erasure_row_is_absent
from read_recipe_slot import read_owned_recipe_slot

ID = r"[0-9a-f]{64}"
UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
MAX_BYTES = 262144
BASE = "/v2/community/expert/"
OWNER = re.compile(BASE + r"jobs/([0-9a-f]{64})(?:/(review|publish|acceptance-receipt|hide|republish))?")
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
    extra = []
    if native_writer_uid is not None:
        if transaction is None:
            raise Denied()
        extra.append(db.path("/".join(native_erasure_operation_path(native_writer_uid))))
    body = {"documents": names + extra}
    if transaction is not None:
        body["transaction"] = transaction
    if mask is not None:
        body["mask"] = {"fieldPaths": mask}
    rows = db.request("batchGet", body)
    if extra and not native_erasure_row_is_absent(rows, extra[0]):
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
    if uid is not None:
        pilot = expert.get("pilotUids")
        if type(pilot) is not list or not 1 <= len(pilot) <= 10 or uid not in pilot:
            raise Denied()


def _owner_id(uid, job):
    owner = sha256(uid.encode()).hexdigest()
    return owner, f"{owner}-{job}"


def _visibility_path(owner):
    return f"communityAccountVisibility/{owner}"


def _is_visible(marker):
    # Only the trusted gateway will own these documents; unknown states fail closed.
    return marker is None or marker.get("state") == "visible"


def _is_public(record):
    return (bool(record) and record.get("status") == "published"
            and record.get("publicationVisibility", "visible") == "visible")


def _mark_owner_visible(db, expert, records):
    owners = {record.get("ownerKey") for record in records
              if record and type(record.get("ownerKey")) is str
              and re.fullmatch(ID, record["ownerKey"])}
    keys = sorted(owners)
    markers = _read(db, tuple(_visibility_path(key) for key in keys)) if keys else []
    visible = {key for key, marker in zip(keys, markers, strict=True) if _is_visible(marker)}
    return [bool(record) and (record.get("ownerKey") in visible
            if type(record.get("ownerKey")) is str and re.fullmatch(ID, record["ownerKey"])
            else "ownerKey" not in record and expert.get("requireAttributedPublicMedia") is not True)
            for record in records]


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
        publication_id = trusted["publicationId"]
        if (e or {}).get("individualVisibilityEnabled") is True:
            media, = _read(db, (f"expertV2PublicMedia/{publication_id}",),
                           mask=["status", "ownerKey", "publicationVisibility"])
            if not media or media.get("ownerKey") != owner or media.get("status") != "published":
                raise Unavailable()
            visibility = media.get("publicationVisibility", "visible")
            if visibility not in ("visible", "hidden"):
                raise Unavailable()
            result = {"status": "hidden" if visibility == "hidden" else "published", "id": publication_id}
            if c.get("writesEnabled") is True and _mark_owner_visible(db, e, [media])[0]:
                result["individualVisibilityEnabled"] = True
            return result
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


def _publish(db, uid, job, reviewed, clock):
    owner, identifier = _owner_id(uid, job)
    doc_id = sha256(identifier.encode()).hexdigest()
    paths = ("config/community", "config/expertRecipeQueue", f"expertV2TrustedJobs/{identifier}",
             f"expertV2PrivateReviews/{identifier}", f"expertV2PublicMedia/{doc_id}",
             f"expertV2PublicationCounts/{owner}", "expertV2PublicFeed/recent", _visibility_path(owner))
    txn = db.request("beginTransaction", {})["transaction"]
    committed = False
    try:
        c, e, state, item, public, count, feed, visibility = _read(db, paths, txn, native_writer_uid=uid)
        _policy(c, e, uid, write=True)
        if not _is_visible(visibility):
            raise Denied()
        if not state or state.get("owner") != owner:
            raise Unavailable()
        if state.get("status") == "published" and public:
            if not compare_digest(public.get("sha256", ""), reviewed):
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
        db.request("commit", {"transaction": txn, "writes": [
            write(paths[2], state | {"status": "published", "publicationId": doc_id}),
            write(paths[4], reply, True),
            write(paths[5], {"active": total + 1}),
            write(paths[6], {"ids": ([doc_id] + [x for x in recent if x != doc_id])[:20]}),
        ]})
        committed = True
        return doc_id
    finally:
        if not committed:
            try:
                db.request("rollback", {"transaction": txn})
            except Exception:
                pass


def _guest(db, identifier):
    c, e, public = _read(db, ("config/community", "config/expertRecipeQueue",
                              f"expertV2PublicMedia/{identifier}"))
    _policy(c, e, public=True)
    if not _is_public(public) or not _mark_owner_visible(db, e, [public])[0]:
        raise Unavailable()
    return _wire_image(public, binary=True)


def _feed(db):
    c, e, index = _read(db, ("config/community", "config/expertRecipeQueue", "expertV2PublicFeed/recent"))
    _policy(c, e, public=True)
    ids = (index or {}).get("ids", [])
    if (type(ids) is not list or len(ids) > 20 or any(
            type(value) is not str or not re.fullmatch(ID, value) for value in ids)
            or len(set(ids)) != len(ids)):
        raise Unavailable()
    if not ids:
        return {"items": []}
    # One bounded lookup. Do not pull or expose binary payloads, owner identity or prompts in the guest response.
    metadata = _read(db, tuple(f"expertV2PublicMedia/{identifier}" for identifier in ids),
                     mask=["status", "mime", "sha256", "hotspotX", "hotspotY", "ownerKey", "publicationVisibility"])
    visible = _mark_owner_visible(db, e, metadata)
    return {"items": [{"id": identifier} | _public_image_metadata(record)
                      for identifier, record, allowed in zip(ids, metadata, visible, strict=True)
                      if allowed and _is_public(record)]}


def _change_publication_visibility(db, uid, job, visible):
    owner, key = _owner_id(uid, job)
    media_id = sha256(key.encode()).hexdigest()
    paths = ("config/community", "config/expertRecipeQueue", f"expertV2TrustedJobs/{key}",
             f"expertV2PublicMedia/{media_id}", _visibility_path(owner), "expertV2PublicFeed/recent")
    txn = db.request("beginTransaction", {})["transaction"]
    committed = False
    try:
        config, expert, trusted, media, account, feed = _read(
            db, paths, txn, native_writer_uid=uid,
            mask=["enabled", "writesEnabled", "pilotUids", "individualVisibilityEnabled", "owner",
                  "ownerKey", "publicationId", "status", "sha256", "reviewSha256", "state", "ids",
                  "publicationVisibility"],
        )
        _policy(config, expert, uid, write=True)
        if expert.get("individualVisibilityEnabled") is not True:
            raise Unavailable()
        if not _is_visible(account):
            raise Denied()
        if (not trusted or trusted.get("owner") != owner or trusted.get("status") != "published"
                or trusted.get("publicationId") != media_id or not media or media.get("ownerKey") != owner
                or media.get("status") != "published"):
            raise Unavailable()
        digest = media.get("sha256")
        if (type(digest) is not str or not re.fullmatch(ID, digest)
                or trusted.get("reviewSha256") != digest):
            raise Unavailable()
        target = "visible" if visible else "hidden"
        current = media.get("publicationVisibility", "visible")
        if current not in ("visible", "hidden"):
            raise Conflict()
        result = {"status": "published" if visible else "hidden", "id": media_id}
        if current == target:
            return result
        writes = [{"update": {"name": db.path(paths[3]), "fields": fields({"publicationVisibility": target})},
                   "updateMask": {"fieldPaths": ["publicationVisibility"]}, "currentDocument": {"exists": True}}]
        if visible:
            recent = (feed or {}).get("ids", [])
            if (type(recent) is not list or len(recent) > 20
                    or any(type(item) is not str or not re.fullmatch(ID, item) for item in recent)
                    or len(set(recent)) != len(recent)):
                raise Conflict()
            if media_id not in recent:
                writes.append({"update": {"name": db.path(paths[5]), "fields": fields({"ids": ([media_id] + recent)[:20]})},
                               "updateMask": {"fieldPaths": ["ids"]}})
        db.request("commit", {"transaction": txn, "writes": writes})
        committed = True
        return result
    finally:
        if not committed:
            try:
                db.request("rollback", {"transaction": txn})
            except Exception:
                pass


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


def make_publication_wsgi(db, verify_firebase, clock=lambda: datetime.now(timezone.utc)):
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
            elif owner and method == ("POST" if owner[2] in ("publish", "hide", "republish") else "GET"):
                actor = _principal(env, verify_firebase)
                if owner[2] == "acceptance-receipt":
                    result = _acceptance_receipt(db, actor, owner[1])
                elif owner[2] in ("hide", "republish"):
                    if env.get("CONTENT_LENGTH", "0") not in ("", "0"):
                        raise ValueError()
                    result = _change_publication_visibility(db, actor, owner[1], owner[2] == "republish")
                elif method == "POST":
                    result = {"status": "published", "id": _publish(db, actor, owner[1], _confirmation(env), clock)}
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
