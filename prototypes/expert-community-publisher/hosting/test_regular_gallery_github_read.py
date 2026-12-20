"""Synthetic real JWT signature verification plus zero-network lookup fixtures."""
from base64 import b64decode
from hashlib import sha256
from io import BytesIO
import json
import os
import time
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from cryptography.hazmat.primitives.asymmetric import rsa
import jwt

import regular_gallery_github_read as gate
import render_wsgi as render
from regular_publication_mount import make_regular_wsgi
from firestore_server import Document, Firestore, FirestoreError, Timestamp, decode_fields
from PIL import Image

STABLE = "a" * 64


class GithubRegularReadTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        cls.wrong = rsa.generate_private_key(public_exponent=65537, key_size=2048)

    def get_claims(self):
        now = int(time.time())
        return gate._REQUIRED | {"iss": gate.ISSUER, "aud": gate.AUDIENCE, "iat": now,
                                 "nbf": now - 1, "exp": now + 300}

    def invoke(self, claims, *, key=None, request=None, enabled=True, proof=None):
        token = jwt.encode(claims, key or self.key, algorithm="RS256", headers={"kid": "fixture"})
        jwks = SimpleNamespace(get_signing_key=lambda kid: SimpleNamespace(key=self.key.public_key()))
        db = SimpleNamespace(prefix=gate.PREFIX)
        raw = json.dumps({"stableId": STABLE}).encode() if request is None else request
        env = {"PATH_INFO": gate.ROUTE, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
               "CONTENT_LENGTH": str(len(raw)), "wsgi.input": BytesIO(raw), "HTTP_AUTHORIZATION": "Bearer " + token}
        observed = []

        def start(status, headers):
            observed.append((status, dict(headers)))

        with patch.object(gate, "read_trusted_regular_stable_visibility",
                          return_value=proof if proof is not None else {"visibility": "retired"}) as reader:
            result = b"".join(gate._make_lookup(db, jwks, enabled=enabled)(env, start))
            return observed[0], json.loads(result), reader, db

    def test_only_exact_approved_workflow_can_read_one_sanitized_id(self):
        proof = {"visibility": "current", "pngSha256": "b" * 64, "profileSha256": "c" * 64}
        result, body, reader, db = self.invoke(self.get_claims(), proof=proof)
        self.assertEqual("200 OK", result[0])
        self.assertEqual("no-store", result[1]["Cache-Control"])
        self.assertEqual(proof, body)
        reader.assert_called_once_with(db, STABLE, enabled=True)
        self.assertNotIn(STABLE, str(body))

    def test_bad_signature_identity_and_expiry_make_zero_reads(self):
        good = self.get_claims()
        variants = [
            good | {"exp": good["iat"] - 1},
            good | {"aud": "different"},
            good | {"iss": "https://different.example"},
            good | {"repository_id": "1"},
            good | {"repository": "other/Pointify"},
            good | {"workflow_ref": gate.WORKFLOW.replace("community-gallery-hourly", "other")},
            good | {"ref": "refs/pull/42/merge"},
            good | {"event_name": "pull_request"},
            good | {"environment": "different-environment"},
            good | {"runner_environment": "self-hosted"},
        ]
        for claims, key in [(v, self.key) for v in variants] + [(good, self.wrong)]:
            result, _, reader, _ = self.invoke(claims, key=key)
            self.assertEqual("403 Forbidden", result[0])
            reader.assert_not_called()

    def test_default_off_bad_body_or_private_proof_do_not_export_anything(self):
        claims = self.get_claims()
        result, _, reader, _ = self.invoke(claims, enabled=False)
        self.assertEqual("404 Not Found", result[0])
        reader.assert_not_called()
        result, _, reader, _ = self.invoke(claims, request=b'{"stableId":"a","stableId":"b"}')
        self.assertEqual("400 Bad Request", result[0])
        reader.assert_not_called()
        result, body, _, _ = self.invoke(claims, proof={"visibility": "retired", "internal": "do-not-export"})
        self.assertEqual("503 Service Unavailable", result[0])
        self.assertEqual({"status": "unavailable"}, body)

    def test_exact_render_source_mount_activates_only_existing_preview_gate(self):
        token = jwt.encode(self.get_claims(), self.key, algorithm="RS256", headers={"kid": "fixture"})
        jwks = SimpleNamespace(get_signing_key=lambda kid: SimpleNamespace(key=self.key.public_key()))
        raw = json.dumps({"stableId": STABLE}).encode()
        self.assertEqual(gate.ROUTE, render.REGULAR_PROOF)

        def response(mount, path, auth=token):
            observed = []
            env = {"PATH_INFO": path, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
                   "CONTENT_LENGTH": str(len(raw)), "wsgi.input": BytesIO(raw), "HTTP_AUTHORIZATION": "Bearer " + auth}
            out = b"".join(mount(env, lambda status, headers: observed.append(status)))
            return observed[0], json.loads(out)

        with patch.dict(os.environ, {"POINTIFY_WORKER_ENABLED": "0"}), \
                patch.object(render, "staged_worker", return_value=lambda *_: []), \
                patch("preview_mount.adc_supplier", side_effect=AssertionError("no live ADC")), \
                patch.object(gate, "_FixedGithubKeys", return_value=jwks), \
                patch.object(gate, "read_trusted_regular_stable_visibility",
                             return_value={"visibility": "retired"}) as lookup:
            with patch.object(render, "enabled", return_value=False):
                self.assertEqual("404 Not Found", response(render.create_app(), gate.ROUTE)[0])
            lookup.assert_not_called()
            with patch.object(render, "enabled", return_value=True):
                app = render.create_app()
                self.assertEqual("403 Forbidden", response(app, gate.ROUTE, auth="invalid")[0])
                lookup.assert_not_called()
                self.assertEqual(("200 OK", {"visibility": "retired"}), response(app, gate.ROUTE))
                self.assertEqual("404 Not Found", response(app, gate.ROUTE + "/extra")[0])
            self.assertEqual(1, lookup.call_count)

    def test_mounted_assets_preserve_exact_bytes_and_commit_only_regular_wakes(self):
        uid, nonce = "synthetic_owner", "d" * 64
        initial, committed, created = (
            "2026-01-01T00:00:01Z", "2026-01-01T00:00:02Z", "2026-01-01T00:00:00Z",
        )
        stamp = Timestamp(initial)
        design = ("designs", uid + "_1")
        head = {"schema": 1, "operationId": nonce, "committedAt": stamp}

        class Fixture:
            prefix = gate.PREFIX
            path = Firestore.path
            write = Firestore.write

            def __init__(self):
                self.rows = {
                    design: Document(initial, {
                        "ownerUid": uid, "slot": "1", "version": 1, "hasImage": False,
                        "status": "published", "publishedAt": stamp, "updatedAt": stamp,
                        "createdAt": Timestamp(created),
                        "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216,
                                    "size": 24, "stroke": 1, "opacity": .9, "x": .25, "y": .3},
                    }),
                    ("regularGalleryHeads", uid + "_1"): Document(initial, head),
                    ("regularGalleryOperations", nonce): Document(initial, head | {"designId": uid + "_1", "action": "publish"}),
                    ("communityAccountErasureAccountGenerations", uid): Document(initial, {"createdAtMs": 1_740_000_000_000}),
                    ("config", "community"): Document(initial, {"enabled": True, "publicReadEnabled": True, "writesEnabled": True}),
                }
                self.transactions = 0
                self.commits = []

            def read(self, tx, *paths, require_complete):
                assert tx == "fixture" and require_complete
                return [self.rows.get(path) for path in paths]

            def transact(self, callback, *, read_only=False):
                self.transactions += 1
                out, writes = callback("fixture")
                if writes:
                    assert read_only is False
                    for write in writes:
                        doc = write["update"]
                        path = tuple(doc["name"].split("/documents/", 1)[1].split("/", 1))
                        previous = self.rows.get(path)
                        condition = {"updateTime": previous.version} if previous else {"exists": False}
                        assert write["currentDocument"] == condition
                        stamp = committed if len(writes) == 6 else f"2026-01-01T00:00:04.{len(self.commits):03}Z"
                        self.rows[path] = Document(stamp, decode_fields(doc["fields"]))
                    self.commits.append(writes)
                return out

        db = Fixture()
        source = db.rows[design]
        buff = BytesIO()
        frame = Image.new("RGBA", (100, 100))
        frame.paste("white", (15, 12, 20, 26))
        frame.save(buff, format="PNG")
        expected_png = buff.getvalue()
        wakes = []
        dispatch_fault = []

        def dispatch(event):
            if dispatch_fault:
                raise RuntimeError("synthetic dispatch failure")
            wakes.append((event, len(db.commits)))

        regular = make_regular_wsgi(
            db, lambda _: {"sub": uid, "auth_time": 1_760_000_000, "email_verified": True},
            lambda *_, **__: expected_png,
            post_commit_dispatch=dispatch,
        )

        def owner_request(action, payload):
            raw = json.dumps(payload).encode()
            result = []
            list(regular({
                "PATH_INFO": "/v2/community/expert/regular/slots/1/" + action, "REQUEST_METHOD": "POST",
                "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(raw)),
                "HTTP_AUTHORIZATION": "Bearer synthetic-id", "wsgi.input": BytesIO(raw),
            }, lambda status, _: result.append(status)))
            return result[0]

        with patch("regular_publication_mount.token_hex", return_value=STABLE):
            self.assertEqual("200 OK", owner_request("finalize", {"candidateNonce": nonce}))
            self.assertEqual("200 OK", owner_request("finalize", {"candidateNonce": nonce}))
        expected_hint = {"kind": "regular", "stableId": STABLE}
        self.assertEqual([(expected_hint, 1)], wakes)
        self.assertEqual(6, len(db.commits[0]))
        sidecar, = (doc for path, doc in db.rows.items() if path[0] == "regularGalleryCanonicalProfile")
        expected_profile = sidecar.fields["profile"]
        jwks = SimpleNamespace(get_signing_key=lambda kid: SimpleNamespace(key=self.key.public_key()))
        gate_wsgi = gate._make_lookup(db, jwks, enabled=True)
        self.assertEqual(gate.ASSETS_ROUTE, render.REGULAR_ASSETS)
        wsgi = render.create_render_wsgi(lambda *_: [], regular_proof=gate_wsgi)

        def request(path, jwt_key=None):
            raw = json.dumps({"stableId": STABLE}).encode()
            token = jwt.encode(self.get_claims(), jwt_key or self.key, algorithm="RS256", headers={"kid": "fixture"})
            result = []
            response = b"".join(wsgi({
                "PATH_INFO": path, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
                "CONTENT_LENGTH": str(len(raw)), "HTTP_AUTHORIZATION": "Bearer " + token,
                "wsgi.input": BytesIO(raw),
            }, lambda status, headers: result.append(status)))
            self.assertNotIn(STABLE, response.decode())
            return result[0], json.loads(response)

        baseline = db.transactions
        status, _ = request(gate.ASSETS_ROUTE, self.wrong)
        self.assertEqual(("403 Forbidden", baseline), (status, db.transactions))
        status, saved = request(gate.ASSETS_ROUTE)
        self.assertEqual(("200 OK", baseline + 1), (status, db.transactions))
        self.assertEqual(expected_png, b64decode(saved.pop("pngBase64"), validate=True))
        self.assertEqual(expected_profile, b64decode(saved.pop("profileBase64"), validate=True))
        self.assertEqual(sha256(expected_png).hexdigest(), saved["pngSha256"])
        self.assertEqual(sha256(expected_profile).hexdigest(), saved["profileSha256"])
        self.assertEqual(("200 OK", saved), request(gate.ROUTE))
        hidden = "2026-01-01T00:00:03Z"
        db.rows[design] = Document(hidden, source.fields | {
            "status": "hidden", "updatedAt": Timestamp(hidden),
            "ownerManualHide": {"prior": "published", "generationMs": None,
                                "incarnation": Timestamp(created), "hiddenAt": Timestamp(hidden)},
        })
        self.assertEqual(("200 OK", {"visibility": "retired"}), request(gate.ASSETS_ROUTE))
        self.assertEqual("200 OK", owner_request("reconcile", {"incarnation": "1767225600:0"}))
        self.assertEqual("200 OK", owner_request("reconcile", {"incarnation": "1767225600:0"}))
        self.assertEqual([(expected_hint, 1), (expected_hint, 2)], wakes)
        restored = "2026-01-01T00:00:05Z"
        db.rows[design] = Document(restored, source.fields | {"updatedAt": Timestamp(restored)})
        self.assertEqual("200 OK", owner_request("reconcile", {"incarnation": "1767225600:0"}))
        self.assertEqual([(expected_hint, 1), (expected_hint, 2), (expected_hint, 3)], wakes)
        stale = "2026-01-01T00:00:06Z"
        db.rows[design] = Document(stale, source.fields | {"updatedAt": Timestamp(stale), "status": "deleted"})
        self.assertEqual("409 Conflict", owner_request("reconcile", {"incarnation": "1767225600:0"}))
        self.assertEqual(3, len(wakes))
        dispatch_fault.append(True)
        hidden_again = "2026-01-01T00:00:07Z"
        db.rows[design] = Document(hidden_again, source.fields | {
            "status": "hidden", "updatedAt": Timestamp(hidden_again),
            "ownerManualHide": {"prior": "published", "generationMs": None,
                                "incarnation": Timestamp(created), "hiddenAt": Timestamp(hidden_again)},
        })
        self.assertEqual("200 OK", owner_request("reconcile", {"incarnation": "1767225600:0"}))
        self.assertEqual((4, 3), (len(db.commits), len(wakes)))

    def test_access_scoped_transport_stops_expired_or_mutating_requests_before_credentials(self):
        def token():
            self.fail("no credentials expected for rejected transition")

        future = Firestore("pointify-community-preview", oauth_token=token, read_deadline=time.monotonic() + 8)
        with self.assertRaisesRegex(FirestoreError, "READ_SCOPE"):
            future.request("POST", ":commit", {"transaction": "fixture", "writes": []})
        expired = Firestore("pointify-community-preview", oauth_token=token, read_deadline=time.monotonic() - 1)
        with self.assertRaisesRegex(FirestoreError, "DEADLINE_EXCEEDED"):
            expired.request("POST", ":beginTransaction", {"options": {"readOnly": {}}})
