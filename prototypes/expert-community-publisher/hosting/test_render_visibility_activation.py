"""Small integration check for actual dependency and policy wiring (no remote I/O)."""
from dataclasses import replace
from types import SimpleNamespace
from unittest import TestCase, mock

from firestore_server import Firestore
from preview_visibility_activation import (
    _approved_plan_mode, _DURABLE_PLAN_PREDECESSOR, ReviewedRenderVisibilityInputs, build_reviewed_render_visibility, reviewed_render_lookup_authority,
    reviewed_free_render_https_ingress, verify_preview_publication_inventory, reviewed_preview_receipt_storage,
)
from preview_visibility_firebase_rest import IDENTITY_TOOLKIT_SCOPE, PreviewIdentityToolkitAuthority
from preview_visibility_spark_policy import SparkProofLimits

_PROJECT = "pointify-community-preview"
_FIXED_POLICY = "2026-12-14T00:00:00Z"
_TX = "synthetic-read-transaction"


class ActivationTest(TestCase):
    def setUp(self):
        self.firestore_token = mock.Mock(side_effect=AssertionError("unexpected Firestore token"))
        self.auth_token = mock.Mock(side_effect=AssertionError("unexpected Auth token"))
        self.authority = PreviewIdentityToolkitAuthority(_PROJECT, IDENTITY_TOOLKIT_SCOPE, self.auth_token)
        self.approved_scope = mock.Mock(return_value=True)
        self.approved_owner = mock.Mock(return_value=True)
        self.receipt_ready = mock.Mock(return_value=True)
        self.config = ReviewedRenderVisibilityInputs(
            firestore_oauth_token=self.firestore_token, firebase_lookup_authority=self.authority,
            signed_preview_cert_sha256="a"*64, signed_preview_version_code=100482,
            expert_policy_update_time=_FIXED_POLICY, proof_limits=SparkProofLimits(60, 3, 30, 10, 90),
            trusted_https=lambda _: False, prove_attribution_scope=self.approved_scope,
            prove_owner_attribution=self.approved_owner, prove_receipt_storage_ready=self.receipt_ready)

    def test_unreviewed_or_incomplete_configuration_cannot_build(self):
        for inputs in (None, replace(self.config, firebase_lookup_authority=None),
                       replace(self.config, expert_policy_update_time=""),
                       replace(self.config, prove_attribution_scope=None),
                       replace(self.config, prove_owner_attribution=None),
                       replace(self.config, signed_preview_version_code=True)):
            self.assertIsNone(build_reviewed_render_visibility(inputs))
        self.firestore_token.assert_not_called()
        self.auth_token.assert_not_called()

    def test_pins_routes_and_auth_then_rechecks_exact_scope_before_owner_predicate(self):
        startup = build_reviewed_render_visibility(self.config)
        deps = startup.prepare_dependencies(423)
        self.assertIs(type(deps.db), Firestore)
        self.assertIs(deps.db.token, self.firestore_token)
        self.assertIs(deps.firebase_lookup_authority, self.authority)
        self.assertIsNone(deps.firebase_admin_app)
        self.assertEqual(deps.approved_signing_digests, ("a"*64,))
        self.assertEqual(deps.approved_version_codes, (100482,))
        self.assertEqual(deps.worker_pid, 423)

        def transact(callback, *, read_only):
            self.assertTrue(read_only)
            result, writes = callback(_TX)
            self.assertEqual(writes, [])
            return result

        ready = SimpleNamespace(version=_FIXED_POLICY, fields={"requireAttributedPublicMedia":True})
        stale = SimpleNamespace(version="2026-12-14T00:01:00Z", fields=ready.fields)
        with mock.patch.object(deps.db, "transact", side_effect=transact), mock.patch.object(
                deps.db, "read", return_value=[ready]) as read, mock.patch.object(
                deps.db, "request", side_effect=lambda method, path, body: ([{"missing": deps.db.path(
                    ("expertV2PublicFeed", "recent")), "readTime": _FIXED_POLICY}] if path == ":batchGet"
                    else [{"readTime":_FIXED_POLICY}])):
            self.assertTrue(startup.verify_readiness(deps))
            read.assert_called_with(_TX, ("config","expertRecipeQueue"), mask=["requireAttributedPublicMedia"])
            self.assertTrue(deps.prove_attribution(deps.db, _TX, "synthetic_owner"))
            self.approved_owner.assert_called_once_with(deps.db, _TX, "synthetic_owner")
            read.return_value = [stale]
            self.assertFalse(startup.verify_readiness(deps))
            self.assertFalse(deps.prove_attribution(deps.db, _TX, "synthetic_owner"))
            self.approved_owner.assert_called_once()
            read.return_value = [ready]
            self.approved_scope.return_value = False
            self.assertFalse(startup.verify_readiness(deps))
            self.assertFalse(deps.prove_attribution(deps.db, _TX, "synthetic_owner"))
        self.firestore_token.assert_not_called()
        self.auth_token.assert_not_called()


class RenderApprovalModeTest(TestCase):
    def test_old_approval_does_not_start_another_deploy_without_explicit_review(self):
        old, new, now = _DURABLE_PLAN_PREDECESSOR, "a" * 40, 2_000_000_000
        self.assertIsNone(_approved_plan_mode(old, now - 1, new, "", now))
        self.assertIsNone(_approved_plan_mode(old, now - 1, old, "1", now))
        self.assertIsNone(_approved_plan_mode("b" * 40, now - 1, new, "1", now))
        self.assertEqual(_approved_plan_mode(old, now - 1, new, "1", now), "durable")

    def test_new_plan_can_only_be_durable_by_explicit_opt_in(self):
        commit, now = "a" * 40, 2_000_000_000
        self.assertIsNone(_approved_plan_mode(commit, None, commit, "", now))
        self.assertEqual(_approved_plan_mode(commit, None, commit, "1", now), "durable")
        self.assertEqual(_approved_plan_mode(commit, now + 1, commit, "0", now), "finite")
        self.assertIsNone(_approved_plan_mode(commit, now + 172801, commit, "0", now))
        self.assertIsNone(_approved_plan_mode(commit, now, commit, "0", now))


class RenderLookupAuthorityTest(TestCase):
    def test_only_existing_preview_render_identity_gets_only_identitytoolkit_scope(self):
        from google.oauth2.service_account import Credentials

        signer = mock.Mock(side_effect=AssertionError("must not sign in setup"))
        worker = "pointify-render-worker@pointify-community-preview.iam.gserviceaccount.com"
        credentials = Credentials(signer, worker, "https://oauth2.googleapis.com/token", project_id=_PROJECT)
        for project, address in (("different-project", worker), (_PROJECT, "different-worker@example.com")):
            self.assertIsNone(reviewed_render_lookup_authority(
                Credentials(signer, address, "https://oauth2.googleapis.com/token", project_id=project)))
        self.assertIsNone(reviewed_render_lookup_authority(None))
        scoped = SimpleNamespace(valid=True, token="synthetic-read-scope", refresh=mock.Mock())
        with mock.patch.object(credentials, "with_scopes", return_value=scoped) as with_scopes:
            authority = reviewed_render_lookup_authority(credentials)
            self.assertEqual(authority.project, _PROJECT)
            self.assertEqual(authority.scope, IDENTITY_TOOLKIT_SCOPE)
            self.assertEqual(authority.access_token(), "synthetic-read-scope")
            with_scopes.assert_called_once_with((IDENTITY_TOOLKIT_SCOPE,))
            scoped.refresh.assert_not_called()
        signer.assert_not_called()


class RenderPublicIngressTest(TestCase):
    def test_unreviewed_plan_or_wrong_service_cannot_provide_tls_authority(self):
        service = "srv-dcdmtdnlot8c73926ue0"
        self.assertIsNone(reviewed_free_render_https_ingress(service_id=service, free_web_service_verified=False))
        self.assertIsNone(reviewed_free_render_https_ingress(service_id="another", free_web_service_verified=True))
        route = reviewed_free_render_https_ingress(service_id=service, free_web_service_verified=True)
        host = "pointify-expert-preview-backup.onrender.com"
        import os
        env = dict(RENDER="true", RENDER_SERVICE_ID=service, GOOGLE_CLOUD_PROJECT=_PROJECT)
        with mock.patch.dict(os.environ, env, clear=True):
            self.assertTrue(route({"HTTP_HOST":host, "wsgi.url_scheme":"http"}))
            self.assertFalse(route({"HTTP_HOST":"other", "HTTP_X_FORWARDED_PROTO":"https"}))
            self.assertFalse(route({"HTTP_X_FORWARDED_HOST":host, "HTTP_X_FORWARDED_PROTO":"https"}))
        with mock.patch.dict(os.environ, dict(env, GOOGLE_CLOUD_PROJECT="production"), clear=True):
            self.assertFalse(route({"HTTP_HOST":host, "HTTP_X_FORWARDED_PROTO":"https"}))


class PublicationInventoryCoverageTest(TestCase):
    def test_exact_closed_legacy_inventory_and_real_attributed_publication(self):
        from hashlib import sha256
        from firestore_server import fields
        from publication_gateway import _owner_id
        db = Firestore(_PROJECT, oauth_token=lambda: "never-network")
        hidden_id = "b" * 64
        owner, job_key = _owner_id("preview-local-fixture-user", "d" * 64)
        public_id = sha256(job_key.encode()).hexdigest()
        root = "expertV2PublicMedia"
        job = "expertV2TrustedJobs"
        feed = db.path(("expertV2PublicFeed", "recent"))
        hidden = {"status":"hidden"}
        active = {"status":"published", "ownerKey":owner}
        trusted = {"status":"published", "owner":owner, "publicationId":public_id}
        ids = [public_id]
        snapshot = [(hidden_id, hidden), (public_id, active)]
        def document(collection, key, values):
            return {"document":{"name":db.path((collection, key)), "fields":fields(values)}}
        def request(method, suffix, body):
            self.assertEqual(method, "POST")
            self.assertEqual(body["transaction"], _TX)
            if suffix == ":batchGet":
                self.assertEqual(body["documents"], [feed])
                return [{"found":{"name":feed, "fields":fields({"ids":ids})}}]
            query = body["structuredQuery"]
            if query["from"][0]["collectionId"] == root:
                self.assertEqual(query["select"], {"fields":[{"fieldPath":"status"}, {"fieldPath":"ownerKey"}]})
                return [document(root, identifier, v) for identifier, v in snapshot]
            return [document(job, job_key, trusted)]
        def ready(verified=True):
            return verify_preview_publication_inventory(db, _TX,
                reviewed_provider_scope=lambda *_:verified, reviewed_hidden_ids=frozenset({hidden_id}))
        with mock.patch.object(db, "request", side_effect=request):
            self.assertTrue(ready())
            self.assertFalse(ready(False))
            ids.append(hidden_id)
            self.assertFalse(ready())
            ids.remove(hidden_id)
            trusted["owner"] = "e" * 64
            self.assertFalse(ready())
            trusted["owner"] = owner
            snapshot.append(("f" * 64, {"status":"published"}))
            self.assertFalse(ready())
            snapshot.pop()
            hidden["status"] = "published"
            self.assertFalse(ready())


class ReceiptStorageReadinessTest(TestCase):
    def test_committed_exact_probe_and_readback_are_required(self):
        import os
        commit = "e" * 40
        ready = reviewed_preview_receipt_storage(reviewed_commit=commit)
        db = Firestore(_PROJECT, oauth_token=lambda:"not-used")
        path = ("nativePreviewVisibilityProofReceipts", "operator-storage-probe-v1")
        row = None
        def read(tx, *paths):
            self.assertEqual(paths, (path,))
            return [row]
        def transact(callback, *, read_only=False):
            nonlocal row
            result, writes = callback(_TX)
            if read_only:
                self.assertEqual(writes, [])
            else:
                self.assertEqual(len(writes), 1)
                self.assertEqual(writes[0]["update"]["name"], db.path(path))
                self.assertEqual(writes[0]["currentDocument"], {"exists":False})
                from firestore_server import decode_fields
                row = SimpleNamespace(fields=decode_fields(writes[0]["update"]["fields"]))
            return result
        correct = dict(RENDER="true", RENDER_SERVICE_ID="srv-dcdmtdnlot8c73926ue0",
                       GOOGLE_CLOUD_PROJECT=_PROJECT, RENDER_GIT_COMMIT=commit)
        with mock.patch.dict(os.environ, dict(correct, RENDER_GIT_COMMIT="x"), clear=True):
            self.assertFalse(ready(db))
        with mock.patch.dict(os.environ, correct, clear=True), mock.patch.object(db,"read", side_effect=read), \
                mock.patch.object(db,"transact", side_effect=transact) as tx:
            self.assertTrue(ready(db))
            self.assertTrue(ready(db))
            self.assertEqual(tx.call_count, 2)
        with mock.patch.dict(os.environ, correct, clear=True), mock.patch.object(db,"transact", side_effect=PermissionError):
            self.assertFalse(reviewed_preview_receipt_storage(reviewed_commit=commit)(db))
