"""Draft authenticated same-record transaction adapter; not a deployed route.

Private stage/receipt live inside existing owner-erased job/review documents.
The renderer admission and exact projection planner must be implemented before
this adapter can be registered. Neither a caller nor ordinary create/confirm may
write the private stage. A single outstanding stage and latest receipt bound
stored data; older request replays safely conflict after a newer revision.
"""
from dataclasses import fields as dataclass_fields
from datetime import datetime, timezone
import json
import re

from creator_portfolio_enrollment import CreatorEnrollmentUnavailable, _owner
from expert_same_record_update import UpdateBinding, plan_same_record, recipe_digest
from publication_gateway import (
    BASE, Conflict, Denied, ID, Unavailable, _attempt_expert_delivery,
    _expert_delivery_path, _expert_delivery_row, _policy, _principal,
)


ADMISSION = "publicationUpdateAdmission"
STAGE = "pendingPublicationUpdate"
RECEIPT = "lastPublicationUpdate"
PREFIX = "projects/pointify-community-preview/databases/(default)/documents"


def _context(db, tx, uid, binding):
    owner, ident = binding.validate(uid)
    client = db.client
    if client.prefix != PREFIX:
        raise Denied()
    community, expert = client.read(tx, ("config", "community"),
                                    ("config", "expertRecipeQueue"), require_complete=True)
    c, e = community.fields if community else {}, expert.fields if expert else {}
    _policy(c, e, uid, write=True)
    if e.get("sameRecordUpdateEnabled") is not True or e.get("individualVisibilityEnabled") is not True:
        raise Unavailable()
    try:
        generation, _ = _owner(client, tx, uid)
    except CreatorEnrollmentUnavailable:
        raise Denied() from None
    if generation != binding.owner_generation:
        raise Conflict()
    paths = (("expertV2TrustedJobs", ident), ("expertV2PrivateReviews", ident),
             ("expertV2PublicMedia", binding.publication), _expert_delivery_path(binding.publication))
    trusted, review, public, delivery = client.read(tx, *paths, require_complete=True)
    if trusted is None or review is None or public is None or delivery is None:
        raise Unavailable()
    if trusted.fields.get("owner") != owner:
        raise Denied()
    return generation, paths, trusted, review, public, delivery


def _patch(client, path, row, patch):
    if row is None or not isinstance(row.version, str) or not row.version or not patch:
        raise Unavailable()
    result = client.write(path, patch, version=row.version)
    result["updateMask"] = {"fieldPaths": sorted(patch)}
    return result


def _result(binding, digest, visibility, revision, *, status="updated"):
    return {"status": status, "id": binding.publication, "sha256": digest,
            "revision": revision, "visibility": visibility}


def _confirmed_digest(value):
    if type(value) is not str or re.fullmatch(ID, value) is None:
        raise ValueError()
    return value


def read_update_receipt(db, uid, binding, reviewed_sha, clock):
    """Owner-only readback; never invokes the writer on unknown transport outcome."""
    reviewed_sha = _confirmed_digest(reviewed_sha)
    def inspect(tx):
        generation, _, trusted, review, public, _ = _context(db, tx, uid, binding)
        receipt = trusted.fields.get(RECEIPT)
        if receipt is None or receipt.get("commitment") != binding.commitment(uid):
            # Exact latest stage may be awaiting confirmation; nothing is inferred
            # about a missing/stale receipt from a local request or released slot.
            raise Unavailable()
        plan = plan_same_record(uid, binding, current_generation=generation,
                                trusted=trusted.fields, current_review=review.fields,
                                public=public.fields, stage=None, receipt=receipt, now=clock())
        if plan is not None or receipt.get("sha256") != reviewed_sha:
            raise Conflict()
        return _result(binding, reviewed_sha, public.fields.get("publicationVisibility", "visible"),
                       receipt["revision"]), []
    return db.client.transact(inspect, read_only=True)


def commit_staged_update(db, uid, binding, reviewed_sha, clock, *, projection_plan, dispatch):
    """Exact masked CAS and projection plan in one owner transaction.

    projection_plan is trusted server-side code, never HTTP input; it must use the
    exact same transaction, verify the existing canonical image-page source and
    produce only same-record projection replacement writes. If unavailable, do
    not register the route or fall back to the create-only producer.
    """
    reviewed_sha = _confirmed_digest(reviewed_sha)
    if not callable(projection_plan) or not callable(dispatch):
        raise Unavailable()
    client = db.client
    def change(tx):
        generation, paths, trusted, review, public, delivery = _context(db, tx, uid, binding)
        receipt = trusted.fields.get(RECEIPT)
        if receipt is not None and receipt.get("commitment") != binding.commitment(uid):
            # A new request may supersede a previous committed receipt only at
            # the exact newer prior revision; the planner enforces this CAS.
            receipt = None
        plan = plan_same_record(uid, binding, current_generation=generation,
                                trusted=trusted.fields, current_review=review.fields,
                                public=public.fields, stage=review.fields.get(STAGE),
                                receipt=receipt, now=clock())
        if plan is None:
            if receipt.get("sha256") != reviewed_sha:
                raise Conflict()
            return _result(binding, reviewed_sha, public.fields.get("publicationVisibility", "visible"),
                           receipt["revision"]), []
        admission = trusted.fields.get(ADMISSION)
        stage = review.fields.get(STAGE)
        if (type(admission) is not dict or set(admission) != {"commitment", "state", "lease", "expiresAt", "recipe"}
                or admission.get("commitment") != binding.commitment(uid)
                or admission.get("state") != "ready"
                or type(admission.get("lease")) is not str or re.fullmatch(ID, admission["lease"]) is None
                or type(admission.get("expiresAt")) is not int or admission["expiresAt"] <= int(clock().timestamp())
                or admission.get("recipe") != stage.get("recipe")
                or recipe_digest(admission["recipe"]) != binding.recipe_sha256
                or plan.receipt["sha256"] != reviewed_sha):
            raise Conflict()
        before = _expert_delivery_row(delivery, binding.publication)
        desired = "hidden" if plan.visibility == "hidden" else "current"
        if before is None or before["visibility"] != desired:
            raise Conflict()
        # Read/validate all projection dependencies before returning any writes.
        # The preexisting create-only PNG producer is NOT this callback.
        derived_writes = projection_plan(client, tx, uid=uid, binding=binding,
                                         old_public=public.fields,
                                         new_public=public.fields | plan.public_patch)
        if type(derived_writes) is not list:
            raise Unavailable()
        writes = [
            _patch(client, paths[0], trusted, plan.trusted_patch | {RECEIPT: plan.receipt}),
            _patch(client, paths[1], review, plan.private_patch | {STAGE: None}),
            _patch(client, paths[2], public, plan.public_patch),
            _patch(client, paths[3], delivery, {"state": "pending"}),
            *derived_writes,
        ]
        return _result(binding, reviewed_sha, plan.visibility, plan.receipt["revision"]), writes
    # Atomic persistence precedes the existing opaque gallery wake. A lost RPC
    # acknowledgement can only be reconciled via the exact owner receipt, never create.
    result = client.transact(change)
    _attempt_expert_delivery(db, uid, binding.job, dispatch)
    return result


def _request(env, action):
    if env.get("CONTENT_TYPE") != "application/json" or env.get("HTTP_TRANSFER_ENCODING") or env.get("QUERY_STRING"):
        raise ValueError()
    length = int(env.get("CONTENT_LENGTH", "0"))
    if not 1 <= length <= 2048:
        raise ValueError()
    def unique(pairs):
        data = dict(pairs)
        if len(data) != len(pairs):
            raise ValueError()
        return data
    raw = env["wsgi.input"].read(length)
    if len(raw) != length:
        raise ValueError()
    value = json.loads(raw, object_pairs_hook=unique)
    extras = {"admit": {"recipe"}, "review": set(), "commit": {"reviewed_sha256", "confirmed"},
              "receipt": {"reviewed_sha256"}}[action]
    if type(value) is not dict or set(value) != {field.name for field in dataclass_fields(UpdateBinding)} | extras:
        raise ValueError()
    if action == "commit" and value.pop("confirmed") is not True:
        raise ValueError()
    reviewed = _confirmed_digest(value.pop("reviewed_sha256")) if "reviewed_sha256" in extras else None
    recipe = value.pop("recipe") if action == "admit" else None
    return UpdateBinding(**value), reviewed, recipe


def make_update_wsgi(db, verify_firebase, *, projection_plan, dispatch, schedule_render,
                     clock=lambda: datetime.now(timezone.utc)):
    """Review-only factory. Deployment must explicitly register completed rails."""
    if not all(callable(value) for value in (projection_plan, dispatch, schedule_render)):
        raise ValueError("Trusted update dependencies required")
    # Local import avoids an import cycle in the trusted renderer module.
    from expert_update_render import admit_update, read_update_review
    def app(env, start):
        try:
            paths = {BASE + "update/" + action: action for action in ("admit", "review", "commit", "receipt")}
            action = paths.get(env.get("PATH_INFO"))
            if env.get("REQUEST_METHOD") != "POST" or action is None:
                raise Unavailable()
            uid = _principal(env, verify_firebase)
            binding, reviewed, recipe = _request(env, action)
            binding.validate(uid)
            if action == "admit":
                accepted = admit_update(db, uid, binding, recipe, clock)
                if accepted == "claimed":
                    result = {"status": "processing"}
                elif accepted == "ready":
                    result = {"status": "ready_for_review"}
                else:
                    # The private worker lease is passed only to the trusted scheduler.
                    # No user receives it, and same-request retries never schedule twice.
                    if schedule_render(uid, binding, accepted) is not True:
                        raise RuntimeError("Revision scheduling not confirmed")
                    result = {"status": "processing"}
            elif action == "review":
                result = read_update_review(db, uid, binding, clock)
            elif action == "receipt":
                result = read_update_receipt(db, uid, binding, reviewed, clock)
            else:
                result = commit_staged_update(db, uid, binding, reviewed, clock,
                                              projection_plan=projection_plan, dispatch=dispatch)
            status = "200 OK"
        except Denied:
            status, result = "403 Forbidden", {"status": "forbidden"}
        except Unavailable:
            status, result = "404 Not Found", {"status": "not_found"}
        except Conflict:
            status, result = "409 Conflict", {"status": "invalid_state"}
        except (ValueError, TypeError, KeyError):
            status, result = "400 Bad Request", {"status": "invalid_request"}
        except Exception:
            status, result = "503 Service Unavailable", {"status": "unavailable"}
        body = json.dumps(result, separators=(",", ":")).encode()
        start(status, [("Content-Type", "application/json"), ("Cache-Control", "no-store"),
                       ("Content-Length", str(len(body))), ("X-Content-Type-Options", "nosniff")])
        return [body]
    return app
