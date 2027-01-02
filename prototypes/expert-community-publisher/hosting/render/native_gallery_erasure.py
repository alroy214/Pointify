"""Exact authenticated Preview owner gallery retirement. No arbitrary owner/path input."""
from hashlib import sha256
import json
from firestore_server import native_erasure_operation_path
from expert_credit_projection import (PREFIX, UID_RE, _progress_identity, _anchor_path, Unavailable,
    OWNER_CREDITS, _owner_credit_ids, prepare_owner_retirement_chunk)
from regular_firebase_direct import exact_owner_erasure_consent
from generation_enrollment import _JWT, _positive_time, LookupDenied

ADMISSIONS = "communityGalleryNativeErasureAdmissions"
SEALS = "communityGalleryOwnerErasureSeals"
CONTRACT = {"schema": 2, "ownerIndexVersion": 1, "writerFenceVersion": 2, "publicReaderVersion": 2, "galleryRetirementVersion": 1}


def prepare_native_admission(db, tx, *, uid, verified_generation, enabled=False):
    if (enabled is not True or getattr(db, "prefix", None) != PREFIX or type(tx) is not str or not tx
            or type(uid) is not str or UID_RE.fullmatch(uid) is None
            or type(verified_generation) is not int or verified_generation <= 0):
        raise Unavailable()
    owner = sha256(uid.encode("ascii")).hexdigest()
    collection, key = native_erasure_operation_path(uid)
    contract, operation, upper, lower_fence, upper_fence, vector, expert, generation = db.read(
        tx, ("config", "nativeAccountDeletion"), (collection, key), (collection, key.upper()),
        ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper()),
        ("communityVectorAccountVisibility", uid), ("communityAccountVisibility", owner),
        ("communityAccountErasureAccountGenerations", uid), require_complete=True)
    marker = {"state": "erasing", "revision": 0}
    if (contract is None or contract.fields != CONTRACT or operation is None
            or any(x is not None for x in (upper, lower_fence, upper_fence))
            or vector is None or expert is None or vector.fields != marker or expert.fields != marker
            or operation.fields.get("state") != "preparing"
            or not exact_owner_erasure_consent(db, tx, uid, verified_generation)
            or (generation is not None and generation.fields.get("createdAtMs") != verified_generation)):
        raise Unavailable()
    op = operation.fields
    (receipt,) = db.read(tx, ("communityAccountErasureClientReceipts", op["clientReceipt"]), require_complete=True)
    if receipt is None or receipt.fields != {"state": "in_process"}:
        raise Unavailable()
    progress_path, identity = _progress_identity(owner, verified_generation, op)
    anchor_path = _anchor_path(owner, verified_generation)
    pending_anchor = ("communityGalleryPendingRetirementAnchors", anchor_path[1])
    pending_progress = ("communityGalleryPendingRetirementProgress", progress_path[1])
    admission_path, seal_path = (ADMISSIONS, key), (SEALS, key)
    admission, seal, *progress = db.read(tx, admission_path, seal_path, anchor_path, progress_path, pending_anchor, pending_progress,
        require_complete=True)
    expected = identity | {"kind": "native-gallery-erasure"}
    complete = expected | {"state": "complete"}
    if admission is None:
        if seal is not None or any(row is not None for row in progress):
            raise Unavailable()
        first = True
        write = db.write(admission_path, expected, exists=False)
    else:
        if admission.fields != expected or any(row is None for row in progress):
            raise Unavailable()
        if seal is not None and seal.fields != complete:
            raise Unavailable()
        first = False
        write = None
    if generation is None:
        from expert_image_postcommit import OWNER_PENDING, _pending_ids
        from regular_firestore_contract import _opaque
        paths = [("regularGalleryStableSlots", _opaque("pointify-regular-private-slot-v1", f"{uid}_{i}")) for i in range(1, 11)]
        rows = db.read(tx, *paths, (OWNER_CREDITS, owner), (OWNER_PENDING, owner), require_complete=True)
        if (len(rows) != 12 or any(row is not None for row in rows[:10])
                or _owner_credit_ids(rows[10]) or _pending_ids(rows[11])):
            raise Unavailable()
    return {"receipt": op["clientReceipt"], "requestedAt": op["requestedAt"], "generation": verified_generation,
            "hasGeneration": generation is not None, "first": first, "admissionWrite": write,
            "sealPath": seal_path, "sealFields": complete, "priorSeal": seal}


def retire_native_owner_gallery(db, *, uid, verified_generation, enabled=False):
    def apply(tx):
        ctx = prepare_native_admission(db, tx, uid=uid, verified_generation=verified_generation, enabled=enabled)
        result, writes = prepare_owner_retirement_chunk(db, tx, uid, expected_client_receipt=ctx["receipt"],
            expected_requested_at=ctx["requestedAt"], expected_generation=ctx["generation"],
            allow_create_anchor=ctx["first"], allow_missing_generation=not ctx["hasGeneration"])
        if result not in ("pending", "accepted"):
            raise Unavailable()
        if ctx["priorSeal"] is not None:
            if result != "accepted" or writes or ctx["admissionWrite"] is not None:
                raise Unavailable()
        else:
            if ctx["first"]:
                if not writes:
                    raise Unavailable()
                writes = [ctx["admissionWrite"], *writes]
            if result == "accepted":
                writes.append(db.write(ctx["sealPath"], ctx["sealFields"], exists=False))
        if len(writes) > 150:
            raise Unavailable()
        return {"status": "complete" if result == "accepted" else "pending",
                "receiptSha256": ctx["sealFields"]["clientReceiptSha256"]}, writes
    if enabled is not True:
        raise Unavailable()
    return db.transact(apply)


def verified_erasure_generation(claims, lookup_result):
    """Deletion only: same live Auth identity, including unverified-email owners."""
    uid = claims.get("sub") if type(claims) is dict else None
    auth_time, issued = claims.get("auth_time"), claims.get("iat")
    firebase = claims.get("firebase", {})
    if (type(uid) is not str or UID_RE.fullmatch(uid) is None or type(auth_time) is not int
            or type(issued) is not int or not 0 < auth_time <= issued or type(firebase) is not dict or firebase.get("tenant")):
        raise LookupDenied()
    users = lookup_result.get("users") if type(lookup_result) is dict else None
    if type(users) is not list or len(users) != 1 or type(users[0]) is not dict:
        raise LookupDenied()
    user = users[0]
    if user.get("localId") != uid or user.get("disabled", False) is not False or user.get("tenantId"):
        raise LookupDenied()
    created = _positive_time(user.get("createdAt"))
    if created // 1000 > auth_time:
        raise LookupDenied()
    valid_since = user.get("validSince")
    if valid_since is not None and valid_since != "0" and _positive_time(valid_since) > auth_time:
        raise LookupDenied()
    return uid, created


def make_native_gallery_erasure_wsgi(db_factory, verify, lookup, *, enabled=False):
    def reply(start,status,value):
        body=json.dumps(value,separators=(",", ":")).encode("ascii")
        start(status,[("Content-Type","application/json"),("Content-Length",str(len(body))),
                      ("Cache-Control","no-store"),("X-Content-Type-Options","nosniff")])
        return [body]
    def app(env,start):
        if enabled is not True:
            return reply(start,"404 Not Found",{"status":"unavailable"})
        if (env.get("REQUEST_METHOD") != "POST" or env.get("QUERY_STRING")
                or env.get("CONTENT_LENGTH") not in (None,"","0") or env.get("HTTP_TRANSFER_ENCODING")
                or env.get("HTTP_CONTENT_ENCODING")):
            return reply(start,"400 Bad Request",{"status":"unavailable"})
        raw=env.get("HTTP_AUTHORIZATION","")
        if type(raw) is not str or not raw.startswith("Bearer ") or not _JWT.fullmatch(raw[7:]):
            return reply(start,"401 Unauthorized",{"status":"unavailable"})
        try:
            claims=verify(raw[7:])
            if type(claims) is not dict:
                raise LookupDenied()
            uid,generation=verified_erasure_generation(claims,lookup(raw[7:]))
        except LookupDenied:
            return reply(start,"403 Forbidden",{"status":"unavailable"})
        except Exception:
            return reply(start,"503 Service Unavailable",{"status":"unavailable"})
        try:
            result=retire_native_owner_gallery(db_factory(uid),uid=uid,verified_generation=generation,enabled=True)
            return reply(start,"200 OK",result)
        except Exception:
            return reply(start,"503 Service Unavailable",{"status":"unavailable"})
    return app
