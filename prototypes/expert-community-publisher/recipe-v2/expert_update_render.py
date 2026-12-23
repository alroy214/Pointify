"""Private, quota-fenced Expert revision rendering on the canonical worker.

Only trusted Preview worker code may call render_admitted_update. All user-facing
admission must derive uid via existing verified Firebase principal. No endpoint
is registered here, and no public row is written by admission or render.
"""
from datetime import timezone
from hashlib import sha256
from io import BytesIO
from secrets import token_hex

from PIL import Image

from expert_same_record_update import _origin_matches, plan_same_record, recipe_digest
from expert_update_transaction import ADMISSION, RECEIPT, STAGE, _context, _patch
from firestore_server import Timestamp
from pointify_recipe_worker import MAX_RESULT
from publication_gateway import Conflict, _wire_image
from publication_limits import reserve_render, utc_day
from render_recipe import render_recipe_v2


LEASE_SECONDS = 180
REVIEW_SECONDS = 900


def _base(uid, binding, generation, trusted, review, public):
    """Reject a stale or absent canonical record before spending render quota."""
    owner, _ = binding.validate(uid)
    t, r, p = trusted.fields, review.fields, public.fields
    if (generation != binding.owner_generation or t.get("status") != "published" or
            t.get("publicationWithdrawn", False) is not False or t.get("owner") != owner or
            t.get("publicationId") != binding.publication or
            t.get("publicationRevision", 0) != binding.prior_revision or
            t.get("reviewSha256") != binding.prior_sha256 or r.get("ownerUid") != uid or
            not _origin_matches(r.get("createdAt"), generation) or
            p.get("status") != "published" or p.get("ownerKey") != owner or
            p.get("publicationVisibility", "visible") not in ("visible", "hidden") or
            _wire_image(r)["sha256"] != binding.prior_sha256 or
            _wire_image(p)["sha256"] != binding.prior_sha256):
        raise Conflict()


def _quota_write(client, path, row, values):
    return client.write(path, values, exists=False) if row is None else _patch(client, path, row, values)


def admit_update(db, uid, binding, recipe, clock):
    """Trusted owner admission; charge existing shared/account caps once.

    Returns a worker-only lease token or an existing truthful in-progress state.
    The caller must not serialize the lease or raw recipe in a public response.
    Existing primary and backup publication quotas remain shared; this revision
    stage reserves backup capacity and cannot enter create/confirm.
    """
    if recipe_digest(recipe) != binding.recipe_sha256:
        raise Conflict()
    commitment = binding.commitment(uid)
    token = token_hex(32)
    client = db.client
    def admit(tx):
        generation, paths, trusted, review, public, _ = _context(db, tx, uid, binding)
        _base(uid, binding, generation, trusted, review, public)
        now = clock()
        timestamp = int(now.timestamp())
        prior = trusted.fields.get(ADMISSION)
        receipt = trusted.fields.get(RECEIPT)
        if prior is not None:
            if (type(prior) is not dict or set(prior) != {"commitment", "state", "lease", "expiresAt", "recipe"}
                    or type(prior["expiresAt"]) is not int or prior["state"] not in ("claimed", "ready")):
                raise Conflict()
            if prior["commitment"] == commitment:
                if prior["expiresAt"] <= timestamp:
                    raise Conflict()
                return prior["state"], []
            committed = type(receipt) is dict and receipt.get("commitment") == prior["commitment"]
            if not committed and prior["expiresAt"] > timestamp:
                raise Conflict()
        # New revision, not a second charge on an already admitted request.
        owner, _ = binding.validate(uid)
        day = utc_day(now)
        account_path = ("expertV2QuotaAccount", day + "-" + owner)
        shared_path = ("expertV2QuotaCommunity", day)
        account, shared = client.read(tx, account_path, shared_path, require_complete=True)
        counts = account.fields if account else {}
        totals = shared.fields if shared else {}
        capacity = reserve_render(counts.get("requests", 0), totals.get("renders", 0), totals.get("primary", 0),
                                  verified_email=True, logical_request_already_charged=False,
                                  attempt_already_started=False, primary_available=False)
        admission = {"commitment": commitment, "state": "claimed", "lease": token,
                     "expiresAt": timestamp + LEASE_SECONDS, "recipe": recipe}
        return token, [
            _quota_write(client, account_path, account, {"requests": capacity.account_day}),
            _quota_write(client, shared_path, shared, {"renders": capacity.render_day, "primary": capacity.primary_day}),
            _patch(client, paths[0], trusted, {ADMISSION: admission}),
            _patch(client, paths[1], review, {STAGE: None}),
        ]
    return client.transact(admit)


def render_admitted_update(db, uid, binding, lease, engine, clock):
    """Only the trusted canonical renderer returns bytes; no caller image input."""
    commitment = binding.commitment(uid)
    client = db.client
    def inspect(tx):
        generation, _, trusted, review, public, _ = _context(db, tx, uid, binding)
        _base(uid, binding, generation, trusted, review, public)
        admission = trusted.fields.get(ADMISSION) or {}
        if (admission.get("commitment") != commitment or admission.get("lease") != lease or
                admission.get("state") != "claimed" or type(admission.get("expiresAt")) is not int or
                admission["expiresAt"] <= int(clock().timestamp()) or recipe_digest(admission.get("recipe")) != binding.recipe_sha256):
            raise Conflict()
        return admission, []
    admission = client.transact(inspect, read_only=True)
    recipe = admission["recipe"]
    rendered = render_recipe_v2(engine, recipe)
    payload = rendered.payload
    mime = "image/gif" if recipe["format"] else "image/png"
    if type(payload) is not bytes or not 1 <= len(payload) <= MAX_RESULT:
        raise Conflict()
    with Image.open(BytesIO(payload)) as image:
        if image.size != (18, 18) or image.format != ("GIF" if recipe["format"] else "PNG"):
            raise Conflict()
    now = clock()
    reviewed = {"ownerUid": uid, "createdAt": Timestamp(now.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")),
                "sha256": sha256(payload).hexdigest(), "mime": mime, "payload": payload,
                "hotspotX": rendered.hotspot_x, "hotspotY": rendered.hotspot_y}
    stage = {"commitment": commitment, "recipe": recipe, "review": reviewed}
    def finish(tx):
        generation, paths, trusted, review, public, _ = _context(db, tx, uid, binding)
        _base(uid, binding, generation, trusted, review, public)
        if (trusted.fields.get(ADMISSION) != admission or admission["expiresAt"] <= int(clock().timestamp())
                or review.fields.get(STAGE) is not None):
            raise Conflict()
        # Reuse the exact same-record planner validation now; no canonical patch
        # is committed until explicit owner confirmation in the separate adapter.
        plan_same_record(uid, binding, current_generation=generation, trusted=trusted.fields,
                         current_review=review.fields, public=public.fields, stage=stage, receipt=None, now=clock())
        ready = admission | {"state": "ready", "expiresAt": int(now.timestamp()) + REVIEW_SECONDS}
        return {"status": "ready_for_review", "sha256": reviewed["sha256"]}, [
            _patch(client, paths[0], trusted, {ADMISSION: ready}),
            _patch(client, paths[1], review, {STAGE: stage}),
        ]
    return client.transact(finish)


def read_update_review(db, uid, binding, clock):
    """Owner-only review of actual staged canonical render; no writes."""
    def inspect(tx):
        generation, _, trusted, review, public, _ = _context(db, tx, uid, binding)
        _base(uid, binding, generation, trusted, review, public)
        admission = trusted.fields.get(ADMISSION) or {}
        stage = review.fields.get(STAGE)
        if (type(admission) is not dict or admission.get("commitment") != binding.commitment(uid)
                or admission.get("state") not in ("claimed", "ready")
                or type(admission.get("expiresAt")) is not int or admission["expiresAt"] <= int(clock().timestamp())
                or recipe_digest(admission.get("recipe")) != binding.recipe_sha256):
            raise Conflict()
        if admission["state"] == "claimed":
            if stage is not None:
                raise Conflict()
            return {"status": "processing"}, []
        plan_same_record(uid, binding, current_generation=generation, trusted=trusted.fields,
                         current_review=review.fields, public=public.fields, stage=stage, receipt=None, now=clock())
        return {"status": "ready_for_review", **_wire_image(stage["review"])}, []
    return db.client.transact(inspect, read_only=True)
