"""Protected catalog auth and exact scoped snapshot tests. No live services."""
from base64 import b64decode
from io import BytesIO
import json
from time import monotonic, time
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from cryptography.hazmat.primitives.asymmetric import rsa
import jwt

import regular_gallery_github_catalog as catalog
from firebase_library_source_snapshot import _query
from firebase_library_transport_scope import allows_catalog_operation
from firestore_server import Document, Firestore, FirestoreError
from regular_gallery_github_read import AUDIENCE as ITEM_AUDIENCE, ENVIRONMENT as ITEM_ENV, ISSUER, _JwksUnavailable
from render_wsgi import (REGULAR_ASSETS, REGULAR_PROOF, _catalog_backend_denial, _catalog_log_last,
                         create_app, create_render_wsgi)
from test_firebase_library_exact_top import CUTOFF, date, populated


class CatalogSnapshotAuthTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        cls.other = rsa.generate_private_key(public_exponent=65537, key_size=2048)

    def setUp(self):
        self.db, self.first, _, self.expected = populated()
        self.factory = Mock(return_value=self.db)
        self.jwks = Mock(get_signing_key=Mock(return_value=SimpleNamespace(key=self.key.public_key())))

    def request(self, *, override=None, body=b"{}", key=None, enabled=True, query="", diagnostic=None,
                header=None, backend_diagnostic=None):
        issued = int(time())
        claims = catalog.CLAIMS | {"iss": ISSUER, "aud": catalog.AUDIENCE, "iat": issued,
                                   "nbf": issued - 1, "exp": issued + 300} | (override or {})
        token = jwt.encode(claims, key or self.key, algorithm="RS256", headers={"kid": "synthetic"} | (header or {}))
        lookup = catalog._make_catalog(self.factory, self.jwks, enabled=enabled, cutoff=lambda: CUTOFF, diagnostic=diagnostic,
                                       backend_diagnostic=backend_diagnostic)
        served = create_render_wsgi(lambda *_: [], catalog_snapshot=lookup)
        response = []
        data = b"".join(served({
            "PATH_INFO": catalog.ROUTE, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
            "CONTENT_LENGTH": str(len(body)), "HTTP_AUTHORIZATION": "Bearer " + token, "QUERY_STRING": query,
            "wsgi.input": BytesIO(body),
        }, lambda status, headers: response.append((status, dict(headers)))))
        return response[0], json.loads(data)

    def test_stock_app_keeps_catalog_dark_and_existing_routes(self):
        def worker(_, start):
            start("200 OK", [])
            return [b"health"]
        with patch.dict("os.environ", {"POINTIFY_WORKER_ENABLED": "0"}), patch("render_wsgi.staged_worker", return_value=worker):
            app = create_app()
            seen = []
            def request(path, method):
                return b"".join(app({"PATH_INFO": path, "REQUEST_METHOD": method},
                                    lambda status, _: seen.append(status)))
            self.assertEqual(request("/healthz", "GET"), b"health")
            self.assertEqual(request(catalog.ROUTE, "POST"), b'{"status":"not_found"}')
            self.assertEqual(seen, ["200 OK", "404 Not Found"])

        proof, legacy = Mock(return_value=[b"proof"]), Mock(return_value=[b"legacy"])
        mounted = create_render_wsgi(worker, regular_proof=proof, gallery=legacy)
        for route, expected in ((REGULAR_PROOF, b"proof"), (REGULAR_ASSETS, b"proof"),
                                ("/api/expert/v2/gallery/existing", b"legacy")):
            self.assertEqual(b"".join(mounted({"PATH_INFO": route, "REQUEST_METHOD": "POST"}, None)), expected)
        self.assertEqual(proof.call_count, 2)
        self.assertEqual(legacy.call_count, 1)

    def test_immutable_subject_requires_both_exact_ids_and_environment(self):
        valid_subject = (
            "repo:alroy214@31711733/Pointify@1485379041:"
            "environment:pointify-preview-gallery-top-three-readonly"
        )
        self.assertEqual(catalog.CLAIMS["sub"], valid_subject)
        self.assertEqual(catalog.CLAIMS["repository_owner_id"], "31711733")
        self.assertEqual(self.request(override={"sub": valid_subject, "repository_owner_id": "31711733"})[0][0],
                         "200 OK")
        self.factory.reset_mock()
        for override in (
            {"sub": "repo:alroy214/Pointify:environment:pointify-preview-gallery-top-three-readonly"},
            {"sub": valid_subject.replace("@31711733", "@31711734")},
            {"sub": valid_subject.replace("@1485379041", "@1485379042")},
            {"sub": valid_subject.replace(catalog.ENVIRONMENT, ITEM_ENV)},
            {"repository_owner_id": "31711734"},
            {"repository_owner_id": None},
            {"repository_owner_id": 31711733},  # GitHub's documented numeric IDs are string-valued.
        ):
            with self.subTest(override=override):
                self.assertEqual(self.request(override=override)[0][0], "403 Forbidden")
        self.factory.assert_not_called()

    def test_denial_enum_does_not_distinguish_public_response(self):
        recorded = Mock()
        wrong = "PRIVATE_FIXTURE_NEVER_LOG_THIS"
        for claims, signing_key, stage, fields in (
            ({"sub": wrong, "workflow_ref": wrong}, self.key, "claims", {"sub", "workflow_ref", "job_workflow_ref"}),
            ({"sub": wrong}, self.other, "signature", set()),
            ({"iss": wrong}, self.key, "issuer", set()),
            ({"aud": wrong}, self.key, "audience", set()),
            ({"exp": 1}, self.key, "time", set()),
        ):
            recorded.reset_mock()
            result, payload = self.request(override=claims, key=signing_key, diagnostic=recorded)
            self.assertEqual(result[0], "403 Forbidden")
            self.assertEqual(payload, {"status": "forbidden"})
            phase, reported = recorded.call_args.args
            self.assertEqual((phase, set(reported)), (stage, fields))
            self.assertNotIn(wrong, repr(recorded.call_args))
        self.factory.assert_not_called()

    def test_documented_thumbprint_is_metadata_only(self):
        valid = {"x5t": "A" * 27}
        self.assertEqual(self.request(header=valid)[0][0], "200 OK")
        self.jwks.get_signing_key.assert_called_once_with("synthetic")
        self.factory.reset_mock()
        self.jwks.reset_mock()
        for header in ({"x5t": "A" * 26 + "B"}, {"x5t": "A" * 27 + "="}, {"x5t": 0},
                       {"x5t": "A" * 26}, valid | {"jku": "https://wrong.invalid/key"},
                       valid | {"jwk": {}}, valid | {"crit": ["x5t"]}, valid | {"x5u": "https://wrong.invalid/cert"}):
            with self.subTest(header=tuple(header)):
                result, payload = self.request(header=header)
                self.assertEqual(result[0], "403 Forbidden")
                self.assertEqual(payload, {"status": "forbidden"})
        self.jwks.get_signing_key.assert_not_called()
        self.assertEqual(self.request(header=valid, key=self.other)[0][0], "403 Forbidden")
        self.assertEqual(self.request(header=valid, override={"repository_owner_id": "not-owner"})[0][0],
                         "403 Forbidden")
        self.factory.assert_not_called()

    def test_key_source_distinguishes_unavailable_and_missing_key(self):
        recorded = Mock()
        for error, stage in ((_JwksUnavailable(), "jwks"), (ValueError("private fixture"), "key")):
            self.jwks.get_signing_key.side_effect = error
            result, payload = self.request(diagnostic=recorded)
            self.assertEqual(result[0], "403 Forbidden")
            self.assertEqual(payload, {"status": "forbidden"})
            recorded.assert_called_with(stage, ())
        self.factory.assert_not_called()

    def test_logged_fields_are_allowlisted_and_rate_limited(self):
        with patch.dict(catalog._auth_log_last, clear=True), self.assertLogs("gunicorn.error") as log:
            catalog._log_catalog_denial("claims", ("sub", "UNKNOWN_FIXTURE"))
            catalog._log_catalog_denial("claims", ("repository_id",))
            catalog._log_catalog_denial("UNKNOWN_FIXTURE", ("sub",))
        self.assertEqual(len(log.output), 1)
        self.assertTrue(log.output[0].endswith("catalog-auth-denied phase=claims fields=sub"))
        self.assertNotIn("UNKNOWN_FIXTURE", log.output[0])

    def test_fixed_authority_rejects_per_item_scope_wrong_identity_and_bad_body_before_reader(self):
        rejected = ({"aud": ITEM_AUDIENCE}, {"environment": ITEM_ENV}, {"sub": "not-protected"},
                    {"ref": "refs/pull/7/merge"}, {"repository_id": "0"},
                    {"workflow_ref": "other/path"}, {"event_name": "push"})
        for extra in rejected:
            result, _ = self.request(override=extra)
            self.assertEqual(result[0], "403 Forbidden")
        self.assertEqual(self.request(key=self.other)[0][0], "403 Forbidden")
        self.assertEqual(self.request(body=b'{"limit":999}')[0][0], "400 Bad Request")
        self.assertEqual(self.request(query="collection=users")[0][0], "404 Not Found")
        self.assertEqual(self.request(enabled=False)[0][0], "404 Not Found")
        self.factory.assert_not_called()

    def test_exact_private_output_and_fresh_hide_changes_rank_proof(self):
        status, before = self.request()
        self.assertEqual(status[0], "200 OK")
        self.assertEqual(status[1]["Cache-Control"], "no-store")
        self.assertEqual(set(before), {"schema", "proof", "items"})
        self.assertEqual([b64decode(row["pngBase64"], validate=True) for row in before["items"]],
                         list(self.expected[:3]))
        self.assertTrue(all(set(row) == {"kind", "stem", "caption", "publishedAt", "pngSha256",
                                         "profileSha256", "pngBase64", "profileBase64"} for row in before["items"]))
        self.assertNotIn("SyntheticOwner", str(before))
        row = self.db.rows[self.first]
        self.db.rows[self.first] = Document(date(59), row.fields | {"publicationVisibility": "hidden"})
        status, after = self.request()
        self.assertEqual(status[0], "200 OK")
        self.assertNotEqual(before["proof"], after["proof"])
        self.assertEqual([b64decode(row["pngBase64"], validate=True) for row in after["items"]],
                         list(self.expected[1:]))
        self.assertEqual(2, self.db.read_transactions)

    def test_missing_asset_is_generic_unavailable_not_empty_list(self):
        row = self.db.rows[self.first]
        self.db.rows[self.first] = Document(row.version, {k: v for k, v in row.fields.items() if k != "payload"})
        diagnostic = Mock()
        status, body = self.request(backend_diagnostic=diagnostic)
        self.assertEqual(status[0], "503 Service Unavailable")
        self.assertEqual(body, {"status": "unavailable"})
        diagnostic.assert_called_once_with("expert-exact-asset", "unavailable")

    def test_auth_denials_do_not_emit_backend_diagnostics(self):
        diagnostic = Mock()
        self.assertEqual(self.request(override={"sub": "bad"}, backend_diagnostic=diagnostic)[0][0], "403 Forbidden")
        diagnostic.assert_not_called()

    def test_backend_phase_distinguishes_transport_access_and_proof(self):
        diagnostic = Mock()
        for fault, stage, reason in (
            ("PERMISSION_DENIED", "transaction-open", "backend-access"),
            ("READ_SCOPE", "transaction-open", "local-scope"),
            ("PRIVATE_FIRESTORE_FIXTURE_ERROR", "transaction-open", "backend-error"),
        ):
            diagnostic.reset_mock()
            with patch.object(self.db, "transact", side_effect=FirestoreError(fault)):
                self.assertEqual(self.request(backend_diagnostic=diagnostic)[1], {"status": "unavailable"})
            diagnostic.assert_called_once_with(stage, reason)
            self.assertNotIn("PRIVATE_FIRESTORE_FIXTURE_ERROR", repr(diagnostic.call_args))

    def test_backend_logs_fixed_values_only_once_per_stage_and_reason(self):
        with patch.dict(_catalog_log_last, clear=True), self.assertLogs("gunicorn.error") as log:
            _catalog_backend_denial("configuration", "unavailable")
            _catalog_backend_denial("configuration", "unavailable")
            _catalog_backend_denial("configuration", "PRIVATE_FIELD_NEVER_LOG")
            _catalog_backend_denial("PRIVATE_FIELD_NEVER_LOG", "backend-access")
            _catalog_backend_denial("configuration", "backend-access")
        self.assertEqual(len(log.output), 2)
        self.assertTrue(log.output[0].endswith("catalog-read-unavailable phase=configuration reason=unavailable"))
        self.assertTrue(log.output[1].endswith("catalog-read-unavailable phase=configuration reason=backend-access"))

    def test_catalog_datastore_scope_is_distinct_read_only_and_exact(self):
        db = Firestore("pointify-community-preview", oauth_token=lambda: self.fail("no credential needed"),
                       read_deadline=monotonic() + 40, catalog_snapshot=True)
        query = {"transaction": "fixture", "structuredQuery": _query("designs")}
        self.assertTrue(allows_catalog_operation("POST", ":runQuery", query))
        private = {"transaction": "fixture", "documents": [db.path(("profiles", "SyntheticOwner"))]}
        for suffix, body in ((":commit", {"transaction": "fixture", "writes": []}),
                             (":batchGet", private),
                             (":runQuery", query | {"structuredQuery": query["structuredQuery"] | {"limit": 100}})):
            with self.assertRaisesRegex(FirestoreError, "READ_SCOPE"):
                db.request("POST", suffix, body)
        old = Firestore("pointify-community-preview", oauth_token=lambda: self.fail("no default credential read"),
                        read_deadline=monotonic() + 40)
        with self.assertRaisesRegex(FirestoreError, "READ_SCOPE"):
            old.request("POST", ":runQuery", query)


if __name__ == "__main__":
    unittest.main()
