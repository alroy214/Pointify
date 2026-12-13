"""Tests mock the Firebase Admin boundary, never an actual Firebase account."""
from copy import deepcopy
import os
import sys
from types import ModuleType, SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from account_erasure import FRESH_SECONDS, PREVIEW, Rejected, start
from erasure_identity import preview_erasure_verifier

NOW = 1_799_999_999
UID = "fake_preview_user"
TOKEN = "fixture.header.signature"
ISSUER = "https://securetoken.google.com/" + PREVIEW


class ErasureIdentityTest(unittest.TestCase):
    def setUp(self):
        admin = ModuleType("firebase_admin")
        self.fixture = {
            "uid": UID, "sub": UID, "aud": PREVIEW, "iss": ISSUER, "email_verified": True,
            "auth_time": NOW - 25, "iat": NOW - 1, "exp": NOW + 2000,
            "firebase": {"sign_in_provider": "password"},
        }
        self.check = Mock(return_value=self.fixture)
        self.current_record = SimpleNamespace(uid=UID, email_verified=True, disabled=False,
            tokens_valid_after_timestamp=(NOW - 500) * 1000,
            user_metadata=SimpleNamespace(creation_timestamp=(NOW - 600) * 1000 + 123))
        self.get_user = Mock(return_value=self.current_record)
        admin.auth = SimpleNamespace(verify_id_token=self.check, get_user=self.get_user)
        self.app = SimpleNamespace(project_id=PREVIEW)
        self.env = patch.dict(os.environ, {}, clear=True)
        self.modules = patch.dict(sys.modules, {"firebase_admin": admin})
        self.env.start()
        self.modules.start()
        self.addCleanup(self.modules.stop)
        self.addCleanup(self.env.stop)
        self.verify = preview_erasure_verifier(self.app, clock=lambda: NOW)

    def test_valid_preview_identity_reaches_core_only_with_explicit_confirmation(self):
        verified = self.verify(TOKEN)
        actor = verified.identity
        self.assertEqual(verified.created_at_ms, (NOW - 600) * 1000 + 123)
        self.get_user.assert_called_once_with(UID, app=self.app)
        self.check.assert_called_once_with(TOKEN, app=self.app, check_revoked=True, clock_skew_seconds=0)
        self.assertEqual((actor.uid, actor.project, actor.email_verified, actor.auth_at),
                         (UID, PREVIEW, True, NOW - 25))
        operations = Mock()
        with self.assertRaises(Rejected):
            start(operations, actor, confirm=False, now=NOW)
        operations.begin.assert_not_called()
        key = start(operations, actor, confirm=True, now=NOW)
        operations.begin.assert_called_once_with(key, UID)

    def test_google_and_password_support_and_exact_window_edge(self):
        self.fixture["firebase"]["sign_in_provider"] = "google.com"
        self.fixture["auth_time"] = NOW - FRESH_SECONDS
        self.assertEqual(self.verify(TOKEN).identity.auth_at, NOW - FRESH_SECONDS)
        self.fixture["auth_time"] -= 1
        with self.assertRaises(Rejected):
            self.verify(TOKEN)

    def test_refresh_is_not_reauthentication(self):
        self.fixture.update(auth_time=NOW - FRESH_SECONDS - 1, iat=NOW)
        with self.assertRaises(Rejected):
            self.verify(TOKEN)

    def test_signed_claims_must_match_project_account_and_provider(self):
        changes = (
            {"aud": "pointify-production"},
            {"iss": "https://securetoken.google.com/other-project"},
            {"sub": "other_fake_user"},
            {"uid": "other_fake_user"},
            {"uid": None},
            {"email_verified": False},
            {"email_verified": "true"},
            {"firebase": {"sign_in_provider": "anonymous"}},
            {"firebase": {"sign_in_provider": "custom"}},
            {"firebase": {"sign_in_provider": "google.com", "tenant": "other"}},
        )
        for change in changes:
            with self.subTest(change=change), self.assertRaises(Rejected):
                self.check.return_value = deepcopy(self.fixture) | change
                self.verify(TOKEN)

    def test_missing_malformed_future_or_expired_clock_claims_are_denied(self):
        for field in ("iat", "auth_time", "exp"):
            absent = {key: value for key, value in self.fixture.items() if key != field}
            with self.subTest(field=field), self.assertRaises(Rejected):
                self.check.return_value = absent
                self.verify(TOKEN)
        for change in (
            {"auth_time": str(NOW)}, {"auth_time": True}, {"auth_time": float(NOW - 5)},
            {"auth_time": NOW + 1}, {"iat": NOW + 1}, {"auth_time": NOW, "iat": NOW - 1},
            {"exp": NOW}, {"exp": NOW - 1}, {"exp": None},
        ):
            with self.subTest(change=change), self.assertRaises(Rejected):
                self.check.return_value = deepcopy(self.fixture) | change
                self.verify(TOKEN)

    def test_admin_exceptions_fail_closed_without_disclosing_details(self):
        for label in ("revoked token", "disabled user", "user missing", "cert unavailable"):
            with self.subTest(label=label), self.assertRaises(Rejected) as err:
                self.check.side_effect = RuntimeError("private verifier diagnostics: " + label)
                self.verify(TOKEN)
            self.assertNotIn(label, str(err.exception))
            self.assertTrue(err.exception.__suppress_context__)

    def test_record_cutoff_blocks_authentication_older_than_revocation_even_if_token_is_new(self):
        self.fixture.update(auth_time=NOW - 25, iat=NOW)
        self.current_record.tokens_valid_after_timestamp = (NOW - 20) * 1000
        with self.assertRaises(Rejected):
            self.verify(TOKEN)

    def test_current_record_must_match_uid_verified_status_and_account_generation(self):
        for key, value in (
            ("uid", "other_fake_account"), ("email_verified", False), ("disabled", True),
            ("tokens_valid_after_timestamp", None), ("user_metadata", None),
            ("user_metadata", SimpleNamespace(creation_timestamp=(NOW - 5) * 1000)),
        ):
            changes = vars(self.current_record) | {key: value}
            self.get_user.return_value = SimpleNamespace(**changes)
            with self.subTest(key=key, value=value), self.assertRaises(Rejected):
                self.verify(TOKEN)

    def test_current_account_lookup_error_or_delayed_lookup_cannot_open_gate(self):
        self.get_user.side_effect = RuntimeError("private account metadata")
        with self.assertRaises(Rejected) as err:
            self.verify(TOKEN)
        self.assertNotIn("private account metadata", str(err.exception))
        self.get_user.reset_mock(side_effect=True)
        clock = Mock(side_effect=(NOW, NOW + FRESH_SECONDS))
        retry = preview_erasure_verifier(self.app, clock=clock)
        with self.assertRaises(Rejected):
            retry(TOKEN)

    def test_wrong_admin_project_runtime_emulator_and_bad_bearer_are_denied(self):
        with self.assertRaises(Rejected):
            preview_erasure_verifier(SimpleNamespace(project_id="pointify-production"))
        with patch.dict(os.environ, {"FIREBASE_AUTH_EMULATOR_HOST": "127.0.0.1:9099"}):
            with self.assertRaises(Rejected):
                preview_erasure_verifier(self.app)
            with self.assertRaises(Rejected):
                self.verify(TOKEN)
        for token in (None, "", "not-a-token", "Bearer " + TOKEN, TOKEN + "\n", "x" * 9000):
            with self.subTest(token_type=type(token)), self.assertRaises(Rejected):
                self.verify(token)
        self.check.assert_not_called()

    def test_no_request_claims_freshness_override_or_sdk_fallback(self):
        with self.assertRaises(TypeError):
            self.verify(TOKEN, auth_time=NOW)
        with patch.dict(sys.modules, {"firebase_admin": None}), self.assertRaises(Rejected):
            preview_erasure_verifier(self.app)
        self.check.assert_not_called()


if __name__ == "__main__":
    unittest.main()
