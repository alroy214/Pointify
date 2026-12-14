"""Small integration check for actual dependency and policy wiring (no remote I/O)."""
from dataclasses import replace
from types import SimpleNamespace
from unittest import TestCase, mock

from firestore_server import Firestore
from preview_visibility_activation import (
    ReviewedRenderVisibilityInputs, build_reviewed_render_visibility, reviewed_render_lookup_authority,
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
                deps.db, "read", return_value=[ready]) as read:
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
