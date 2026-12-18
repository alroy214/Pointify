"""V2 owner review and public read API. No endpoint accepts user media."""
from base64 import b64decode, b64encode
from datetime import datetime, timedelta, timezone
from hashlib import sha256
from hmac import compare_digest
import json
import re

from firestore_server import Timestamp, decode_fields, fields, native_erasure_operation_path, native_erasure_row_is_absent
from read_recipe_slot import read_owned_recipe_slot
from vector_gallery_guest import CatalogUnavailable, latest_vector
from vector_gallery_media import vector_svg

ID = r"[0-9a-f]{64}"
UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
MAX_BYTES = 262144
BASE = "/v2/community/expert/"
OWNER = re.compile(BASE + r"jobs/([0-9a-f]{64})(?:/(review|publish|acceptance-receipt))?")
SLOT = re.compile(BASE + r"slots/(10|[1-9])")
GUEST = re.compile(BASE + f"public/({ID})")
GALLERY_DOWNLOAD = re.compile(BASE + f"gallery-download/({ID})")
MIXED_MEDIA = re.compile(BASE + f"community-gallery/v1/(expert|vector)/({ID})/(preview|download)")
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


def _mark_owner_visible(db, expert, records, transaction=None):
    owners = {record.get("ownerKey") for record in records
              if record and type(record.get("ownerKey")) is str
              and re.fullmatch(ID, record["ownerKey"])}
    keys = sorted(owners)
    markers = _read(db, tuple(_visibility_path(key) for key in keys), transaction) if keys else []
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
        reply = {key: item[key] for key in ("payload", "sha256", "mime", "hotspotX", "hotspotY")}
        reply["status"] = "published"
        reply["ownerKey"] = owner
        reply["publishedAt"] = Timestamp(now.astimezone(timezone.utc).isoformat(timespec="microseconds")
                                         .replace("+00:00", "Z"))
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
    if (not public or public.get("status") != "published"
            or not _mark_owner_visible(db, e, [public])[0]):
        raise Unavailable()
    return _wire_image(public, binary=True)


def _gallery_png_metadata(record):
    metadata = _public_image_metadata(record)
    if (metadata["mime"] != "image/png"
            or metadata["hotspotX"] > 0.99 or metadata["hotspotY"] > 0.99):
        return None
    return metadata


def _gallery_download(db, identifier):
    transaction = db.request("beginTransaction", {"options": {"readOnly": {}}})["transaction"]
    try:
        c, e, record = _read(db, ("config/community", "config/expertRecipeQueue",
                                  f"expertV2PublicMedia/{identifier}"), transaction)
        _policy(c, e, public=True)
        if (e.get("galleryCatalogEnabled") is not True
                or not record or record.get("status") != "published"
                or not _mark_owner_visible(db, {"requireAttributedPublicMedia": True},
                                           [record], transaction)[0]):
            raise Unavailable()
        _gallery_timestamp(record.get("publishedAt"))
        # Match the native profile importer without silently moving a hotspot.
        metadata = _gallery_png_metadata(record)
        if metadata is None:
            raise Unavailable()
        x, y = metadata["hotspotX"], metadata["hotspotY"]
        _, image = _wire_image(record, binary=True)
        if not image.startswith(b"\x89PNG\r\n\x1a\n"):
            raise Unavailable()
        return json.dumps({
            "format": "pointify-profile", "version": 1, "name": "Community cursor",
            "shape": "Arrow", "fill": -1, "outline": -16777216,
            "size": 28, "stroke": 1.5, "opacity": 1, "x": x, "y": y,
            "image": b64encode(image).decode("ascii"),
        }, separators=(",", ":"), allow_nan=False).encode()
    finally:
        db.request("rollback", {"transaction": transaction})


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
    mask = ["status", "mime", "sha256", "hotspotX", "hotspotY", "ownerKey"]
    metadata = _read(db, tuple(f"expertV2PublicMedia/{identifier}" for identifier in ids), mask=mask)
    visible = _mark_owner_visible(db, e, metadata)
    return {"items": [{"id": identifier} | _public_image_metadata(record)
                      for identifier, record, allowed in zip(ids, metadata, visible, strict=True)
                      if allowed and record and record.get("status") == "published"]}


def _gallery_timestamp(value):
    normalized = re.fullmatch(
        r"([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(?:\.([0-9]{1,9}))?Z",
        value.value,
    ) if isinstance(value, Timestamp) else None
    if normalized is None:
        raise Unavailable()
    seconds, fraction = normalized.groups()
    try:
        datetime.fromisoformat(seconds + "+00:00")
    except ValueError:
        raise Unavailable() from None
    return f"{seconds}.{(fraction or '').ljust(9, '0')}Z"


def _gallery_feed(db):
    c, e = _read(db, ("config/community", "config/expertRecipeQueue"))
    _policy(c, e, public=True)
    if e.get("galleryCatalogEnabled") is not True:
        raise Unavailable()
    transaction = db.request("beginTransaction", {"options": {"readOnly": {}}})["transaction"]
    try:
        c, e = _read(db, ("config/community", "config/expertRecipeQueue"), transaction)
        _policy(c, e, public=True)
        if e.get("galleryCatalogEnabled") is not True:
            raise Unavailable()
        page_size, limit = 20, 3
        previous, cursor, items, seen = None, None, [], set()
        mask = ("status", "mime", "sha256", "hotspotX", "hotspotY", "ownerKey", "publishedAt")
        for _ in range(4):
            query = {"from": [{"collectionId": "expertV2PublicMedia"}],
                     "select": {"fields": [{"fieldPath": key} for key in mask]},
                     "orderBy": [{"field": {"fieldPath": key}, "direction": "DESCENDING"}
                                 for key in ("publishedAt", "__name__")], "limit": page_size}
            if cursor is not None:
                query["startAt"] = {"values": cursor, "before": False}
            rows = db.request("runQuery", {"transaction": transaction, "structuredQuery": query})
            if type(rows) is not list or not rows or len(rows) > page_size + 1:
                raise Unavailable()
            page = []
            for index, row in enumerate(rows):
                doc = row.get("document")
                if doc is None:
                    if index != len(rows) - 1 or not (row.get("done") is True or row.get("readTime")):
                        raise Unavailable()
                    continue
                if row.get("done") is True and index != len(rows) - 1:
                    raise Unavailable()
                name = doc["name"]
                identifier = name.rsplit("/", 1)[-1]
                if not re.fullmatch(ID, identifier) or db.path(f"expertV2PublicMedia/{identifier}") != name:
                    raise Unavailable()
                record = decode_fields(doc.get("fields", {}))
                published = _gallery_timestamp(record.get("publishedAt"))
                key = published, name
                if identifier in seen or (previous is not None and key >= previous):
                    raise Unavailable()
                seen.add(identifier)
                previous = key
                cursor = [{"timestampValue": record["publishedAt"].value}, {"referenceValue": name}]
                page.append((identifier, published, record))
            if len(page) > page_size:
                raise Unavailable()
            # The same snapshot authorizes all page rows; never return owner keys or binary bytes.
            visible = _mark_owner_visible(db, {"requireAttributedPublicMedia": True},
                                          [row[2] for row in page], transaction)
            for (identifier, published, record), allowed in zip(page, visible, strict=True):
                if allowed and record.get("status") == "published" and len(items) < limit:
                    # Only list formats supported by the associated portable download.
                    metadata = _gallery_png_metadata(record)
                    if metadata is not None:
                        items.append({"id": identifier, "publishedAt": published} | metadata)
            if len(items) == limit or len(page) < page_size:
                return {"items": items}
        raise Unavailable()
    finally:
        db.request("rollback", {"transaction": transaction})



def _mixed_media(db, kind, identifier, mode):
    if kind == "expert":
        profile = _gallery_download(db, identifier)
        if mode == "preview":
            return "image/png", b64decode(json.loads(profile)["image"], validate=True)
        return "application/json", profile
    c, e = _read(db, ("config/community", "config/expertRecipeQueue"))
    _policy(c, e, public=True)
    if e.get("galleryCatalogEnabled") is not True:
        raise Unavailable()
    # A link is bound to one publication (including its first timestamp).
    # The public gallery only advertises the most recent candidates. Expired
    # links are not kept in a durable store and never resolve to another item.
    for item in latest_vector(_gallery_timestamp, include_profile=True):
        if item["id"] == identifier:
            profile = item["profile"]
            return ("image/svg+xml", vector_svg(profile)) if mode == "preview" else ("application/json", profile)
    raise Unavailable()


def _combined_gallery(db):
    expert = _gallery_feed(db)["items"]
    vector = latest_vector(_gallery_timestamp)
    rows = []
    for kind, entries in (("expert", expert), ("vector", vector)):
        for entry in entries:
            rows.append((entry["publishedAt"], kind, entry["id"]))
    rows.sort(reverse=True)
    return {"schema": 1, "complete": True,
            "entries": [{"kind": kind, "id": identifier} for _, kind, identifier in rows[:3]]}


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
        disposition = []
        try:
            owner = OWNER.fullmatch(path)
            guest = GUEST.fullmatch(path)
            download = GALLERY_DOWNLOAD.fullmatch(path)
            mixed = MIXED_MEDIA.fullmatch(path)
            slot = SLOT.fullmatch(path)
            if guest and method == "GET":
                mime, body = _guest(db, guest[1])
            elif download and method == "GET":
                body = _gallery_download(db, download[1])
                disposition = [("Content-Disposition", 'attachment; filename="community-cursor.pointify"')]
            elif path == BASE + "catalog" and method == "GET":
                body = json.dumps(_feed(db)).encode()
            elif mixed and method == "GET":
                mime, body = _mixed_media(db, mixed[1], mixed[2], mixed[3])
                if mixed[3] == "download":
                    disposition = [("Content-Disposition", 'attachment; filename="community-cursor.pointify"')]
                elif mime == "image/svg+xml":
                    disposition = [("Content-Security-Policy", "default-src 'none'; sandbox")]
            elif path == BASE + "community-gallery/v1" and method == "GET":
                body = json.dumps(_combined_gallery(db)).encode()
            elif path == BASE + "gallery-catalog" and method == "GET":
                body = json.dumps(_gallery_feed(db)).encode()
            elif slot and method == "GET":
                actor = _principal(env, verify_firebase)
                body = json.dumps(_slot_status(db, actor, int(slot[1]), clock)).encode()
            elif owner and method == ("POST" if owner[2] == "publish" else "GET"):
                actor = _principal(env, verify_firebase)
                if owner[2] == "acceptance-receipt":
                    result = _acceptance_receipt(db, actor, owner[1])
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
        except CatalogUnavailable:
            status, body = "503 Service Unavailable", b'{"status":"unavailable"}'
        except Conflict:
            status, body = "409 Conflict", b'{"status":"invalid_state"}'
        except (ValueError, KeyError, TypeError):
            status, body = "400 Bad Request", b'{"status":"invalid_request"}'
        except Exception:
            status, body = "503 Service Unavailable", b'{"status":"unavailable"}'
        start(status, [("Content-Type", mime), ("Content-Length", str(len(body))),
                       ("Cache-Control", "no-store"), ("X-Content-Type-Options", "nosniff")] + disposition)
        return [body]
    return app
