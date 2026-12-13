"""Joined fixture: exact Kotlin -> exact #188/#186, real isolated Firestore transactions."""
from hashlib import sha256
from hmac import compare_digest, new as hmac_new
from io import BytesIO
import json
import os
from pathlib import Path
import re
from socketserver import ThreadingMixIn
import subprocess
import sys
from threading import Lock, Thread
import time
from urllib.parse import parse_qs
from uuid import uuid4
from wsgiref.simple_server import WSGIServer, make_server

from run_loopback import Quiet

PINNED = {
    "../firestore_server.py": "6c7697496cda352019189f954635b1c727e7e489370b32cf5038be6c854cbe8d",
    "account_visibility_transport.py": "ae28630fd1796fecca6a09bb08293076245a3b06bffc3de514ac5c947f689be4",
    "vector_account_visibility.py": "dfbf2e6359e595bb55b0cade27a3dbf41f2d0e67489e8d58de50800f0069b690",
    "preview_native_visibility_function.py": "d28455334005a6e9989f9c768f4bbd9f5e448e682b53e6297269a351c362f315",
    "durable_visibility_proof_demo.py": "2eeb6e91b1c79e75896dfddd1c349bfffe3c4714c95b62fc19233eff74391ba2",
    "visibility_app_proof_demo.py": "fdeae14848b0153b44d757724dd3c8820a5ac2a098c37888e0fb5d5e8d7eca15",
}
DEMO_KEY = b"never-a-provider-credential-pointify-joined-fixture"
DEMO_CERT = "a" * 64
FIXTURE_PREFIX = "/__pointify_native_proof_fixture__/"


class FixtureServer(ThreadingMixIn, WSGIServer):
    daemon_threads = True


def load_sources(path):
    for name, digest in PINNED.items():
        if sha256((path / name).read_bytes()).hexdigest() != digest:
            raise SystemExit(f"Wrong pinned #188 source bytes: {name}")
    sys.path.insert(0, str(path.parent))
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


class DurableFixture:
    def __init__(self, db, api, wire, durable, app_proof):
        self.db, self.api, self.wire, self.durable, self.app_proof = db, api, wire, durable, app_proof
        self.owner = "synthetic_a_" + uuid4().hex
        self.neighbor = "synthetic_b_" + uuid4().hex
        self.owner_design, self.neighbor_design = ("designs", self.owner + "_1"), ("designs", self.neighbor + "_1")
        self.backup = ("pointifyPrivateBackups", self.owner, "snapshots", "current")
        self.put(self.owner_design, ownerUid=self.owner, slot="1", status="published")
        self.put(self.neighbor_design, ownerUid=self.neighbor, slot="1", status="published")
        self.put(self.backup, fixture="intact")
        self.put(("config", "expertRecipeQueue"), requireAttributedPublicMedia=True)
        self.put(("syntheticVisibilityProof", self.owner), attributed=True)
        self.commits, self.calls, self.attestations = [], [], []
        self.n = 0
        self.lock = Lock()
        self.clients = tuple(type(db)(durable.PROJECT, emulator=True) for _ in range(2))
        for index, client in enumerate(self.clients):
            self.observe(client, index)
        self.services = tuple(self.build(client) for client in self.clients)
        self.denied = {
            "missing-verifier": self.build(self.clients[0], verify_firebase_revoked_checked=None),
            "missing-app-verifier": self.build(self.clients[0], verify_registered_app=None),
            "no-attribution": self.build(self.clients[0], prove_attribution=lambda *_: False),
            "storage-unready": self.build(self.clients[0], prove_receipt_storage_ready=lambda *_: False),
        }

    def put(self, path, **fields):
        self.db.request("POST", ":commit", {"writes": [self.db.write(path, fields)]})

    def get(self, path):
        def plan(tx):
            row, = self.db.read(tx, path)
            return (row.fields if row else None), []
        return self.db.transact(plan, read_only=True)

    def observe(self, client, index):
        request = client.request

        def observed(method, suffix, body=None):
            result = request(method, suffix, body)
            if suffix == ":commit":
                writes = body["writes"]
                if any("/communityVectorAccountVisibility/" in w.get("update", {}).get("name", "")
                       for w in writes):
                    self.commits.append((index, writes))
            return result

        client.request = observed

    def identity(self, token):
        principals = {"owner-a": self.owner, "owner-a-refreshed": self.owner,
                      "owner-b": self.neighbor, "unverified": self.owner}
        if token not in principals:
            raise PermissionError
        now = int(time.time())
        uid = principals[token]
        return {"uid": uid, "sub": uid, "email_verified": token != "unverified",
                "iss": self.app_proof.ISSUER, "aud": self.wire.PROJECT, "iat": now - 20, "exp": now + 120}

    def verify_provider(self, evidence, *, expected_nonce):
        expected = hmac_new(DEMO_KEY, expected_nonce.encode("ascii"), sha256).hexdigest()
        if not compare_digest(evidence, "fixture-v1." + expected):
            return None
        self.attestations.append(expected_nonce)
        return self.app_proof.VerifiedAppAttestation(
            self.app_proof.PROJECT, self.app_proof.PACKAGE, DEMO_CERT,
            expected_nonce, int(time.time()) + 40,
        )

    def quota(self, db, tx, kind, principal_hash, now):
        path = (self.api._QUOTA, principal_hash)
        row, = db.read(tx, path)
        count = row.fields["count"] if row else 0
        if count >= 40:
            raise PermissionError
        return [db.write(path, {"count": count + 1}, version=row.version if row else None,
                         exists=False if row is None else None)]

    def attributed(self, db, tx, uid):
        row, = db.read(tx, ("syntheticVisibilityProof", uid))
        return bool(row and row.fields.get("attributed") is True)

    def build(self, db, **overrides):
        deps = dict(enabled=True, demo=True, verify_firebase_revoked_checked=self.identity,
                    verify_registered_app=self.verify_provider, registered_cert_sha256=DEMO_CERT,
                    clock=lambda: int(time.time()), admit_proof=self.quota,
                    prove_attribution=self.attributed, prove_receipt_storage_ready=lambda _: True)
        return self.api.PreviewNativeVisibilityFunction(db, **(deps | overrides))

    def handshake(self, env, start, route):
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
            token = self.services[0].challenge(**params)
        else:
            token = self.services[1].issue(**params, challenge=values["challenge"], evidence=values["evidence"])
        return reply(start, "200 OK", token)

    def visibility(self, env, start):
        mode = env.get("HTTP_X_POINTIFY_TEST_FIXTURE", "")
        if mode and mode not in self.denied:
            return reply(start, "400 Bad Request")
        with self.lock:
            server_index = self.n % 2
            self.n += 1
        actual = self.denied[mode] if mode else self.services[server_index]
        payload = None
        if env["REQUEST_METHOD"] == "POST":
            raw = request_body(env, 128)
            env["wsgi.input"] = BytesIO(raw)
            payload = json.loads(raw)
            if type(payload) is dict and set(payload) == {"hidden", "expectedRevision"}:
                assert not any(secret.encode() in raw for secret in (self.owner, self.neighbor, "owner-a", "owner-b"))

        def counted(status, headers):
            self.calls.append((server_index, mode, payload, int(status.split()[0])))
            return start(status, headers)
        return actual(env, counted)

    def app(self, env, start):
        try:
            path = env.get("PATH_INFO")
            if path == self.wire.ROUTE:
                return self.visibility(env, start)
            if path in (FIXTURE_PREFIX + "challenge", FIXTURE_PREFIX + "ticket"):
                return self.handshake(env, start, path.rsplit("/", 1)[1])
            return reply(start, "404 Not Found")
        except PermissionError:
            return reply(start, "403 Forbidden")
        except (ValueError, UnicodeError, TypeError, KeyError):
            return reply(start, "400 Bad Request")

    def assert_results(self):
        successful = [payload for _, mode, payload, status in self.calls if not mode and payload is not None and status == 200]
        assert successful == [{"hidden": True, "expectedRevision": "0"}, {"hidden": False, "expectedRevision": "1"}]
        assert len(self.commits) == 2
        for _, writes in self.commits:
            assert len(writes) == 4, writes
            assert "/" + self.durable.COLLECTION + "/" in writes[0]["delete"]
            assert len([w for w in writes[1:] if "Visibility/" in w.get("update", {}).get("name", "")]) == 2
        # Kotlin races the same exact request through both independent WSGI/Firestore instances.
        legitimate_pair = self.calls[self.first_race_index():][:2]
        assert {row[0] for row in legitimate_pair} == {0, 1}
        assert {row[3] for row in legitimate_pair} == {200, 403}
        assert len(self.attestations) >= 5 and len(set(self.attestations)) == len(self.attestations)
        assert self.get(self.owner_design)["status"] == "published"
        assert self.get(self.neighbor_design)["status"] == "published"
        assert self.get(self.backup) == {"fixture": "intact"}
        assert self.get(("communityVectorAccountVisibility", self.owner)) == {"state": "visible", "revision": 2}
        assert self.get(("communityVectorAccountVisibility", self.neighbor)) is None
        print("Real #188/#186: exactly 2 atomic ticket+visibility commits; cross-instance race, denial gates and neighbor/backup isolation passed")

    def first_race_index(self):
        # First successful mutation is one of the two back-to-back concurrent copies;
        # the preceding logical request was a successful read review (payload=None).
        return next(i + 1 for i, (_, mode, payload, status) in enumerate(self.calls)
                    if not mode and payload is None and status == 200)


def main():
    if not re.fullmatch(r"127\.0\.0\.1:[1-9][0-9]{1,4}", os.getenv("FIRESTORE_EMULATOR_HOST", "")):
        raise SystemExit("Requires an isolated Firestore emulator on IPv4 loopback")
    load_sources(Path(sys.argv[1]).resolve())
    import account_visibility_transport as wire
    import durable_visibility_proof_demo as durable
    import preview_native_visibility_function as api
    import visibility_app_proof_demo as app_proof
    from firestore_server import Firestore
    fixture = DurableFixture(Firestore(durable.PROJECT, emulator=True), api, wire, durable, app_proof)
    with make_server("127.0.0.1", 0, fixture.app, server_class=FixtureServer, handler_class=Quiet) as http:
        reader = Thread(target=http.serve_forever, daemon=True)
        reader.start()
        try:
            subprocess.run([*sys.argv[2:], str(http.server_port)], check=True, timeout=45)
        finally:
            http.shutdown()
            reader.join(timeout=2)
    fixture.assert_results()


if __name__ == "__main__":
    main()
