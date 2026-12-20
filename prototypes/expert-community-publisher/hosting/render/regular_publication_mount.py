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
from regular_firestore_contract import VerifiedRegularOwner, observe_regular_first_publication
from regular_firestore_contract import (
    prepare_regular_first_writes, prepare_regular_reconcile,
    read_trusted_regular_stable_visibility, render_observed_regular,
)

ROUTE = re.compile(r"/v2/community/expert/regular/slots/(10|[1-9])/(finalize|reconcile)")
NONCE = re.compile(r"[a-f0-9]{64}")
BEARER = re.compile(r"Bearer ([A-Za-z0-9._-]{1,4096})")
OWNER = re.compile(r"[A-Za-z0-9_-]{1,128}")


def _pairs(expected, pairs):
    if len(pairs) != 1 or pairs[0][0] != expected:
        raise ValueError("unexpected body")
    return dict(pairs)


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


def _commit_result(db, writes, *, minted_stable=None):
    """Extract a selector from this transaction's exact private write intent."""
    if not writes:
        return None
    if minted_stable is not None:
        expected = db.path(("regularGalleryStableReverse", minted_stable))
        if sum(write.get("update", {}).get("name") == expected
               and write.get("currentDocument") == {"exists": False} for write in writes) == 1:
            return minted_stable
        return None
    if len(writes) != 1:
        return None
    root = db.path(("regularGalleryStableVisibility", "x")).rsplit("/", 1)[0] + "/"
    name = writes[0].get("update", {}).get("name")
    if type(name) is not str or not name.startswith(root):
        return None
    suffix = name[len(root):]
    return suffix if NONCE.fullmatch(suffix) else None


def _after_commit_regular(db, stable_id, dispatch):
    """A best-effort internal hint, not a receipt or an authorization to publish."""
    if not callable(dispatch) or type(stable_id) is not str or not NONCE.fullmatch(stable_id):
        return
    try:
        proof = read_trusted_regular_stable_visibility(db, stable_id, enabled=True)
        if proof == {"visibility": "retired"}:
            dispatch({"kind": "regular", "stableId": stable_id})
        elif (type(proof) is dict and set(proof) == {"visibility", "pngSha256", "profileSha256"}
              and proof["visibility"] == "current"
              and all(type(proof[key]) is str and NONCE.fullmatch(proof[key])
                      for key in ("pngSha256", "profileSha256"))):
            dispatch({"kind": "regular", "stableId": stable_id})
    except Exception:
        # A missed hint cannot change the already committed outcome or expose private diagnostics.
        pass


def make_regular_wsgi(db, verify_claims, render_png, *, post_commit_dispatch=None):
    def reply(start, status, label):
        body = json.dumps({"status": label}, separators=(",", ":")).encode()
        start(status, [("Content-Type", "application/json"), ("Cache-Control", "no-store"),
                       ("Content-Length", str(len(body))), ("X-Content-Type-Options", "nosniff")])
        return [body]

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
        try:
            length = int(env.get("CONTENT_LENGTH", "0"))
            if not 1 <= length <= 192 or env.get("CONTENT_TYPE") != "application/json":
                raise ValueError("invalid frame")
            raw = env["wsgi.input"].read(length)
            if len(raw) != length:
                raise ValueError("invalid frame")
            is_reconcile = route[2] == "reconcile"
            key = "incarnation" if is_reconcile else "candidateNonce"
            body = json.loads(raw, object_pairs_hook=lambda pairs: _pairs(key, pairs))
            value = body[key]
            if type(value) is not str or (not is_reconcile and not NONCE.fullmatch(value)):
                raise ValueError("invalid route body")
        except (KeyError, TypeError, ValueError):
            return reply(start, "400 Bad Request", "invalid_request")
        actor = VerifiedRegularOwner(uid, signed_in, True)
        slot = int(route[1])
        if is_reconcile:
            try:
                def reconcile(tx):
                    writes = prepare_regular_reconcile(db, tx, actor, slot=slot, incarnation_hint=value, enabled=True)
                    stable = _commit_result(db, writes) if post_commit_dispatch is not None else None
                    return stable, writes

                committed = db.transact(reconcile)
            except Unavailable:
                return reply(start, "409 Conflict", "not_ready")
            except Exception:
                return reply(start, "503 Service Unavailable", "unavailable")
            _after_commit_regular(db, committed, post_commit_dispatch)
            return reply(start, "200 OK", "reconciled")
        inputs = {"slot": slot, "candidate_nonce": value, "enabled": True}
        try:
            first = db.transact(
                lambda tx: (observe_regular_first_publication(db, tx, actor, **inputs), []), read_only=True,
            )
            # Render outside the transaction so a hide or erasure can win the race.
            candidate = render_observed_regular(first, render_png=render_png, enabled=True)
            stable_slot_candidate = token_hex(32)
            def finalize(tx):
                writes = prepare_regular_first_writes(
                    db, tx, actor, candidate, stable_slot_candidate=stable_slot_candidate, **inputs,
                )
                stable = _commit_result(db, writes, minted_stable=stable_slot_candidate) if post_commit_dispatch is not None else None
                return stable, writes

            committed = db.transact(finalize)
        except Unavailable:
            return reply(start, "409 Conflict", "not_ready")
        except Exception:
            return reply(start, "503 Service Unavailable", "unavailable")
        _after_commit_regular(db, committed, post_commit_dispatch)
        # No nonce, identity, sidecar, digest or renderer diagnostic is returned.
        return reply(start, "200 OK", "ready")

    return handle
