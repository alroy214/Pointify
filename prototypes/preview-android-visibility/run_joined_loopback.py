"""Joined fixture: #183 Kotlin -> #182 proof -> #168 -> #155 on disposable Firestore."""
from contextvars import ContextVar
from hashlib import sha256
from hmac import compare_digest, new as hmac_new
from io import BytesIO
import json
import os
from pathlib import Path
import re
import subprocess
from socketserver import ThreadingMixIn
import sys
from threading import Thread
import time
from urllib.parse import parse_qs
from wsgiref.simple_server import WSGIServer, make_server

from run_loopback import PINNED, Quiet

NATIVE_PROOF_SHA256 = "c98a310359d25a3f6b793bc83df12dd186b1d05b64b21d77c008986095113daf"
DEMO_KEY = b"never-a-provider-credential-pointify-joined-fixture"
DEMO_CERT = "a" * 64
FIXTURE_PREFIX = "/__pointify_native_proof_fixture__/"


class FixtureServer(ThreadingMixIn, WSGIServer):
    daemon_threads = True


def source(path, files):
    for name, digest in files.items():
        if sha256((path / name).read_bytes()).hexdigest() != digest:
            raise SystemExit(f"Wrong pinned source bytes: {name}")
    sys.path.insert(0, str(path))


def request_body(env, maximum):
    count = env.get("CONTENT_LENGTH", "")
    if not re.fullmatch(r"[1-9][0-9]{0,3}", count) or int(count) > maximum:
        raise ValueError("invalid bounded body")
    data = env["wsgi.input"].read(int(count))
    if len(data) != int(count):
        raise ValueError("incomplete body")
    return data


def bearer(env):
    header = env.get("HTTP_AUTHORIZATION", "")
    if not re.fullmatch("Bearer [A-Za-z0-9._-]{1,100}", header):
        raise PermissionError
    return header[7:]


def reply(start, status, value=""):
    body = value.encode("ascii")
    start(status, [("Content-Type", "text/plain"), ("Cache-Control", "no-store"),
                   ("Content-Length", str(len(body)))])
    return [body]


def bind_fixture(fixture, wire, proof_module):
    current_scope = ContextVar("demo_visibility_proof_scope", default=None)
    writes, valid_attestations, statuses = [], [], []

    def identity(token):
        # A same-UID refresh has different bearer bytes. The ticket must not follow it.
        claims = fixture.verify_identity("owner-a" if token == "owner-a-refreshed" else token)
        now = int(time.time())
        return claims | {"iat": now - 20, "exp": now + 120}

    def verify_provider(evidence, *, expected_nonce):
        expected = hmac_new(DEMO_KEY, expected_nonce.encode("ascii"), sha256).hexdigest()
        if not compare_digest(evidence, "fixture-v1." + expected):
            return None
        valid_attestations.append(expected_nonce)
        return proof_module.VerifiedAppAttestation(
            proof_module.PROJECT, proof_module.PACKAGE, DEMO_CERT,
            expected_nonce, int(time.time()) + 40,
        )

    service = proof_module.VisibilityAppProofDemo(
        verify_firebase_revoked_checked=identity, verify_registered_app=verify_provider,
        registered_cert_sha256=DEMO_CERT, clock=lambda: int(time.time()),
    )

    def verify_ticket(ticket, principal):
        scope = current_scope.get()
        if scope is None:
            return False
        owner = service.consume(**scope, ticket=ticket)
        return principal.project == wire.PROJECT and owner == principal.uid

    actual = fixture.build(verify_firebase=identity, verify_app=verify_ticket)

    def handshake(env, start, route):
        if (env["REQUEST_METHOD"] != "POST" or env.get("QUERY_STRING")
                or env.get("CONTENT_TYPE") != "application/x-www-form-urlencoded"):
            return reply(start, "400 Bad Request")
        form = parse_qs(request_body(env, 1024).decode("ascii"), keep_blank_values=True,
                        strict_parsing=True, max_num_fields=4)
        fields = {"action", "revision"} | ({"challenge", "evidence"} if route == "ticket" else set())
        if set(form) != fields or any(len(vals) != 1 for vals in form.values()):
            return reply(start, "400 Bad Request")
        values = {key: vals[0] for key, vals in form.items()}
        params = dict(bearer=bearer(env), action=values["action"], revision=values["revision"] or None)
        if route == "challenge":
            token = service.challenge(**params)
        else:
            token = service.issue(**params, nonce=values["challenge"], attestation=values["evidence"])
        return reply(start, "200 OK", token)

    def guarded_visibility(env, start):
        if env.get("QUERY_STRING") or env.get("HTTP_TRANSFER_ENCODING") or env.get("HTTP_CONTENT_ENCODING"):
            return reply(start, "400 Bad Request")
        method = env["REQUEST_METHOD"]
        if method == "GET":
            if env.get("CONTENT_LENGTH", "0") not in ("", "0"):
                return reply(start, "400 Bad Request")
            action, revision = "review", None
        elif method == "POST":
            raw = request_body(env, 128)
            # Parse using actual #168, then restore exact bytes for its independent validation.
            env["wsgi.input"] = BytesIO(raw)
            hidden, revision_number = wire._body(env)
            env["wsgi.input"] = BytesIO(raw)
            action, revision = "hide" if hidden else "restore", str(revision_number)
            assert set(json.loads(raw)) == {"hidden", "expectedRevision"}
            assert not any(secret.encode() in raw for secret in (fixture.a, fixture.b, "owner-a", "owner-b"))
            writes.append((action, revision))
        else:
            return reply(start, "405 Method Not Allowed")
        ctx = current_scope.set(dict(bearer=bearer(env), action=action, revision=revision))
        try:
            def counted(status, headers):
                statuses.append((action, revision, int(status.split()[0])))
                return start(status, headers)
            return actual(env, counted)
        finally:
            current_scope.reset(ctx)

    def app(env, start):
        try:
            path = env.get("PATH_INFO")
            if path == wire.ROUTE:
                return guarded_visibility(env, start)
            if path in (FIXTURE_PREFIX + "challenge", FIXTURE_PREFIX + "ticket"):
                return handshake(env, start, path.rsplit("/", 1)[1])
            return reply(start, "404 Not Found")
        except PermissionError:
            return reply(start, "403 Forbidden")
        except (ValueError, UnicodeError, TypeError, KeyError):
            return reply(start, "400 Bad Request")

    return app, writes, valid_attestations, statuses


def main():
    if not re.fullmatch(r"127\.0\.0\.1:[1-9][0-9]{1,4}", os.getenv("FIRESTORE_EMULATOR_HOST", "")):
        raise SystemExit("Requires an isolated Firestore emulator on IPv4 loopback")
    backend, proof = map(lambda name: Path(name).resolve(), sys.argv[1:3])
    sys.path.insert(0, str(backend.parent))
    source(backend, PINNED)
    source(proof, {"visibility_app_proof_demo.py": NATIVE_PROOF_SHA256})
    import account_visibility_transport as wire
    import visibility_app_proof_demo as proof_module
    from test_account_visibility_transport_emulator import VisibilityTransportEmulatorTest
    fixture = VisibilityTransportEmulatorTest("test_review_hide_restore_actual_owner_markers_and_exact_revision")
    fixture.setUp()
    app, writes, attestations, statuses = bind_fixture(fixture, wire, proof_module)
    with make_server("127.0.0.1", 0, app, server_class=FixtureServer, handler_class=Quiet) as http:
        reader = Thread(target=http.serve_forever, daemon=True)
        reader.start()
        try:
            subprocess.run([*sys.argv[3:], str(http.server_port)], check=True, timeout=30)
        finally:
            http.shutdown()
            reader.join(timeout=2)
    assert [(action, revision) for action, revision, status in statuses
            if status == 200 and action != "review"] == [("hide", "0"), ("restore", "1")], statuses
    assert ("hide", "0", 409) in statuses and statuses.count(("hide", "0", 403)) >= 2, statuses
    assert len(attestations) >= 5 and len(attestations) == len(set(attestations))
    assert fixture.get(fixture.a_design)["status"] == "published"
    assert fixture.get(fixture.b_design)["status"] == "published"
    assert fixture.get(fixture.backup) == {"fixture": "intact"}
    assert fixture.get(("communityVectorAccountVisibility", fixture.a)) == {"state": "visible", "revision": 2}
    assert fixture.get(("communityVectorAccountVisibility", fixture.b)) is None
    print(f"Real #168/#155: {len(writes)} scoped mutation attempts, exactly 2 commits; neighbor and backup unchanged")


if __name__ == "__main__":
    main()
