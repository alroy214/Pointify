"""Synthetic real JWT signature verification plus zero-network lookup fixtures."""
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
