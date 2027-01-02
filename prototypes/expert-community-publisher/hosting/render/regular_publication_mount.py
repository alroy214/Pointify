"""Regular-only Preview finalize route. No entrypoint outside the gated Render mount."""
import json
import os
from pathlib import Path
import re
from secrets import token_hex
from selectors import DefaultSelector, EVENT_READ
import subprocess
import sys
import time

from expert_media_ingest import MAX_BYTES
from firebase_gallery_vector import Unavailable, vector_profile
from regular_content_replacement import ReplacementConflict, prepare_replacement_delivery, replace_regular_content
from regular_firestore_contract import (
    VerifiedRegularOwner, inspect_regular_finalize_receipt, _regular_owner_visibility,
    _regular_owner_retirement_or_visibility,
)
from regular_firestore_contract import INCARNATION_HINT, _canonical_instant, _regular_visibility_writes
from regular_firebase_direct import publish_regular_direct
from firestore_server import Timestamp
from regular_firestore_contract import (
    CommittedRegularDispatch, attempt_regular_delivery, prepare_regular_first_writes, prepare_regular_reconcile,
    prepare_regular_reconcile_delivery, render_observed_regular,
)

ROUTE = re.compile(r"/v2/community/expert/regular/slots/(10|[1-9])/(finalize|reconcile|replacement-status|replace)")
NONCE = re.compile(r"[a-f0-9]{64}")
BEARER = re.compile(r"Bearer ([A-Za-z0-9._-]{1,4096})")
OWNER = re.compile(r"[A-Za-z0-9_-]{1,128}")


def _pairs(expected, pairs):
    allowed = [{expected}]
    if expected in ("incarnation", "candidateNonce"):
        allowed.append({expected, "deliveryReceipt"})
    parsed = dict(pairs)
    if len(parsed) != len(pairs) or set(parsed) not in allowed:
        raise ValueError("unexpected body")
    return parsed


def _finalize_pairs(pairs):
    # Exactly one existing native nonce or explicit owner-bound current incarnation.
    keys = [key for key, _ in pairs]
    if "candidateNonce" in keys:
        return _pairs("candidateNonce", pairs)
    parsed = _pairs("incarnation", pairs)
    if set(parsed) != {"incarnation", "deliveryReceipt"}:
        raise ValueError("current recovery requires delivery receipt")
    return parsed


def _inspect_current_finalize(db, tx, actor, slot, hint):
    match = INCARNATION_HINT.fullmatch(hint)
    if match is None:
        raise Unavailable()
    # The slot key is derived solely from the already verified owner identity.
    # Never enumerate heads or accept an operation ID from this recovery request.
    head, = db.read(tx, ("regularGalleryHeads", f"{actor.uid}_{slot}"), require_complete=True)
    nonce = None if head is None else head.fields.get("operationId")
    if type(nonce) is not str or NONCE.fullmatch(nonce) is None:
        raise Unavailable()
    inputs = {"slot": slot, "candidate_nonce": nonce, "enabled": True}
    current, committed = inspect_regular_finalize_receipt(db, tx, actor, **inputs)
    created = current.evidence.source.fields.get("createdAt")
    if type(created) is not Timestamp or _canonical_instant(created.value) != tuple(map(int, match.groups())):
        raise Unavailable()
    return inputs, current, committed


def _bounded_child(path, data, pin):
    deadline = time.monotonic() + 7
    with subprocess.Popen(
        [sys.executable, "-I", str(path)], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL, env={"PATH": os.defpath, "LANG": "C.UTF-8", "CAIRO_PIN": pin},
    ) as proc:
        try:
            proc.stdin.write(data)
            proc.stdin.close()
            output = bytearray()
            with DefaultSelector() as ready:
                ready.register(proc.stdout, EVENT_READ)
                while True:
                    wait = deadline - time.monotonic()
                    if wait <= 0 or not ready.select(wait):
                        raise Unavailable()
                    chunk = os.read(proc.stdout.fileno(), min(65536, MAX_BYTES + 1 - len(output)))
                    if not chunk:
                        break
                    output.extend(chunk)
                    if len(output) > MAX_BYTES:
                        raise Unavailable()
            if not output or proc.wait(timeout=max(0, deadline - time.monotonic())) != 0:
                raise Unavailable()
            return bytes(output)
        except (OSError, subprocess.TimeoutExpired):
            raise Unavailable() from None
        finally:
            if proc.poll() is None:
                proc.kill()


def staged_renderer(native_pin):
    root = Path(__file__).resolve().parent
    path = root / "regular_png_render_worker.py"
    if (type(native_pin) is not str or not NONCE.fullmatch(native_pin)
            or not (root / "regular-png-python").is_dir() or not path.is_file()):
        return None

    def render(record, *, trusted_revision):
        # Only the allowlisted vector recipe reaches the subprocess.
        vector = json.loads(vector_profile(record, owner_visible=True))
        pointer = {k: vector[k] for k in ("shape", "fill", "outline", "size", "stroke", "opacity", "x", "y")}
        data = json.dumps(pointer, separators=(",", ":"), allow_nan=False).encode("ascii")
        if not NONCE.fullmatch(trusted_revision) or len(data) > 512:
            raise Unavailable()
        return _bounded_child(path, data, native_pin)

    return render


def make_regular_wsgi(db, verify_claims, render_png, *, post_commit_dispatch=None, creator_enrollment=False,
                      replacement_enabled=False, firebase_direct=False):
    if type(firebase_direct) is not bool or (firebase_direct and (post_commit_dispatch is not None or creator_enrollment is not True)):
        raise ValueError("Direct publication must be exclusive and creator-enrolled")
    def reply(start, status, label, delivery=None, revision=None):
        payload = {"status": label}
        if revision is not None:
            payload["revision"] = revision
        if delivery is not None:
            payload["delivery"] = delivery
        body = json.dumps(payload, separators=(",", ":")).encode()
        start(status, [("Content-Type", "application/json"), ("Cache-Control", "no-store"),
                       ("Content-Length", str(len(body))), ("X-Content-Type-Options", "nosniff")])
        return [body]

    def replacement_request(env, start, actor, slot, action):
        if replacement_enabled is not True or (post_commit_dispatch is None and not firebase_direct):
            return reply(start, "404 Not Found", "not_supported")
        try:
            length = int(env.get("CONTENT_LENGTH", "0"))
            if not 1 <= length <= 1024 or env.get("CONTENT_TYPE") != "application/json":
                raise ValueError()
            raw = env["wsgi.input"].read(length)
            if len(raw) != length:
                raise ValueError()
            def unique(pairs):
                obj = dict(pairs)
                if len(obj) != len(pairs):
                    raise ValueError()
                return obj
            data = json.loads(raw, object_pairs_hook=unique)
            keys = {"incarnation"}
            if action == "replace":
                keys |= {"expectedRevision", "requestId", "pointer"}
            if type(data) is not dict or set(data) != keys or type(data["incarnation"]) is not str:
                raise ValueError()
            hint = data["incarnation"]
            if action == "replacement-status":
                def confirm(tx):
                    visible, _, version = _regular_owner_visibility(
                        db, tx, actor, slot=slot, incarnation_hint=hint, enabled=True,
                    )
                    if visible["visibility"] != "current":
                        raise ReplacementConflict()
                    return version, []
                revision = db.transact(confirm, read_only=True)
                return reply(start, "200 OK", "updatable", revision=revision)
            result = replace_regular_content(
                db, actor, slot=slot, incarnation_hint=hint, expected_revision=data["expectedRevision"],
                request_id=data["requestId"], pointer=data["pointer"], render_png=render_png, apply=True,
            )
            if firebase_direct:
                # Same authorized canonical result; no new GH wake or render on a replay.
                delivery = publish_regular_direct(db, result.stable_id, enabled=True, require_web_projection=True, expected_visibility="current",
                    expected_source_version=data["expectedRevision"] if result.state=="unchanged" else None,
                    expected_operation=None if result.state=="unchanged" else result.operation_id)
                if delivery != "accepted":
                    return reply(start, "503 Service Unavailable", "retry_same_request")
                if result.state == "unchanged":
                    return reply(start, "200 OK", "unchanged")
                return reply(start, "200 OK", "updated", delivery=delivery)
            if result.state == "unchanged":
                return reply(start, "200 OK", "unchanged")
            try:
                stable = db.transact(lambda tx: prepare_replacement_delivery(
                    db, tx, actor, slot=slot, incarnation_hint=hint, operation=result.operation_id, enabled=True,
                ))
                delivery = attempt_regular_delivery(db, stable, post_commit_dispatch)
            except Exception:
                # The replacement is already committed; never suggest a fresh publish.
                delivery = "pending"
            return reply(start, "200 OK", "updated", delivery=delivery)
        except (ReplacementConflict, Unavailable):
            return reply(start, "409 Conflict", "revision_conflict")
        except (TypeError, KeyError, ValueError):
            return reply(start, "400 Bad Request", "invalid_request")
        except Exception:
            return reply(start, "503 Service Unavailable", "retry_same_request")


    def handle(env, start):
        route = ROUTE.fullmatch(env.get("PATH_INFO", ""))
        if route is None or env.get("REQUEST_METHOD") != "POST":
            return reply(start, "404 Not Found", "not_found")
        auth = BEARER.fullmatch(env.get("HTTP_AUTHORIZATION", ""))
        if auth is None:
            return reply(start, "401 Unauthorized", "access_required")
        try:
            claims = verify_claims(auth[1])
            uid, signed_in = claims["sub"], claims["auth_time"]
            if (type(uid) is not str or not OWNER.fullmatch(uid) or claims.get("email_verified") is not True
                    or type(signed_in) is not int or not 0 < signed_in <= int(time.time())):
                raise ValueError("invalid owner claims")
        except Exception:
            return reply(start, "403 Forbidden", "access_required")
        actor = VerifiedRegularOwner(uid, signed_in, True)
        slot = int(route[1])
        if route[2] in ("replacement-status", "replace"):
            return replacement_request(env, start, actor, slot, route[2])
        try:
            length = int(env.get("CONTENT_LENGTH", "0"))
            if not 1 <= length <= 192 or env.get("CONTENT_TYPE") != "application/json":
                raise ValueError("invalid frame")
            raw = env["wsgi.input"].read(length)
            if len(raw) != length:
                raise ValueError("invalid frame")
            is_reconcile = route[2] == "reconcile"
            body = json.loads(raw, object_pairs_hook=
                              (lambda pairs: _pairs("incarnation", pairs)) if is_reconcile else _finalize_pairs)
            recover_current = not is_reconcile and "incarnation" in body
            key = "incarnation" if is_reconcile or recover_current else "candidateNonce"
            value = body[key]
            want_delivery = "deliveryReceipt" in body
            if want_delivery and (type(body["deliveryReceipt"]) is not int or body["deliveryReceipt"] != 1):
                raise ValueError("invalid receipt version")
            if (type(value) is not str or (not is_reconcile and not recover_current and not NONCE.fullmatch(value))
                    or (recover_current and not INCARNATION_HINT.fullmatch(value))):
                raise ValueError("invalid route body")
        except (KeyError, TypeError, ValueError):
            return reply(start, "400 Bad Request", "invalid_request")
        actor = VerifiedRegularOwner(uid, signed_in, True)
        slot = int(route[1])
        if is_reconcile:
            try:
                def reconcile(tx):
                    if firebase_direct:
                        sanitized, _, version = _regular_owner_retirement_or_visibility(db, tx, actor, slot=slot, incarnation_hint=value, enabled=True)
                        return (sanitized["stableId"],sanitized["visibility"],version), _regular_visibility_writes(db, tx, sanitized)
                    if post_commit_dispatch is not None:
                        return prepare_regular_reconcile_delivery(
                            db, tx, actor, slot=slot, incarnation_hint=value, enabled=True,
                        )
                    return None, prepare_regular_reconcile(
                        db, tx, actor, slot=slot, incarnation_hint=value, enabled=True,
                    )

                committed = db.transact(reconcile)
            except Unavailable:
                return reply(start, "409 Conflict", "not_ready")
            except Exception:
                return reply(start, "503 Service Unavailable", "unavailable")
            if firebase_direct:
                stable,visibility,version=committed
                delivery=publish_regular_direct(db,stable,enabled=True,require_web_projection=True,expected_visibility=visibility,expected_source_version=version)
                if delivery != "accepted":
                    return reply(start, "503 Service Unavailable", "retry_same_request" if want_delivery else "unavailable", delivery=delivery if want_delivery else None)
                return reply(start, "200 OK", "reconciled", delivery=delivery if want_delivery else None)
            delivery = attempt_regular_delivery(db, committed, post_commit_dispatch) if committed else "pending"
            return reply(start, "200 OK", "reconciled", delivery if want_delivery else None)
        def inspect(tx):
            if recover_current:
                return _inspect_current_finalize(db, tx, actor, slot, value)
            inputs = {"slot": slot, "candidate_nonce": value, "enabled": True}
            current, committed = inspect_regular_finalize_receipt(db, tx, actor, **inputs)
            return inputs, current, committed

        try:
            inputs, first, committed = db.transact(lambda tx: (inspect(tx), []), read_only=True)
            existing_current = committed is not None
            if committed is None:
                # Render only a new operation, outside the transaction so hide/erasure can win.
                candidate = render_observed_regular(first, render_png=render_png, enabled=True)
                stable_slot_candidate = token_hex(32)

                def finalize(tx):
                    latest_inputs, _, already_done = inspect(tx)
                    if latest_inputs != inputs:
                        raise Unavailable()
                    if already_done is not None:
                        # Another request won after our read. Use its original; no second create.
                        return already_done, []
                    writes = prepare_regular_first_writes(
                        db, tx, actor, candidate, stable_slot_candidate=stable_slot_candidate,
                        gallery_delivery=post_commit_dispatch is not None, creator_enrollment=creator_enrollment, **inputs,
                    )
                    if not writes:
                        raise Unavailable()
                    return stable_slot_candidate, writes

                committed = db.transact(finalize)
        except Unavailable:
            return reply(start, "409 Conflict", "not_ready")
        except Exception:
            return reply(start, "503 Service Unavailable", "unavailable")
        delivery = "pending"
        if firebase_direct:
            delivery = publish_regular_direct(db, committed, enabled=True,require_web_projection=True,expected_visibility="current",expected_source_version=first.evidence.source.version)
            if delivery != "accepted":
                return reply(start, "503 Service Unavailable", "retry_same_request" if want_delivery else "unavailable", delivery=delivery if want_delivery else None)
            return reply(start, "200 OK", "ready", delivery=delivery if want_delivery else None)
        elif post_commit_dispatch is not None:
            # Only explicit current-owner recovery can consume a downstream failed-prewrite claim.
            # Automatic nonce wakes, normal reconcile and first renders retain their old path.
            recovered = None
            if recover_current and existing_current and type(post_commit_dispatch) is CommittedRegularDispatch and callable(post_commit_dispatch.owner_redrive):
                try:
                    recovered = post_commit_dispatch.owner_redrive(committed)
                except Exception:
                    recovered = "pending"  # ambiguous grant; never fall through to more dispatches
            # Exact same-nonce replay may still drain the existing pending revision, not accepted rows.
            delivery = attempt_regular_delivery(db, committed, post_commit_dispatch) if recovered is None else recovered
        # Opt-in only. "Accepted" means the wake was acknowledged, not that GitHub published.
        return reply(start, "200 OK", "ready", delivery if want_delivery else None)

    return handle
