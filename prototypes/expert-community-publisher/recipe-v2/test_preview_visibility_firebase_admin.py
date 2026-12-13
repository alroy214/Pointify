import os
import sys
from types import ModuleType, SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import preview_visibility_firebase_admin as adapter

TOKEN = "fixture.header.signature"
NOW = 1_800_000_000


class App:
    def __init__(self, name=adapter.APP_NAME, project=adapter.PROJECT, timeout=5):
        self.name = name
        self.project_id = project
        self.options = SimpleNamespace(get={"projectId":project, "httpTimeout":timeout}.get)


class PreviewFirebaseVerifierTest(unittest.TestCase):
    def setUp(self):
        self.app = App()
        self.module = ModuleType("firebase_admin")
        self.module.App = App
        self.module.auth = SimpleNamespace(verify_id_token=Mock())
        self.module.get_app = Mock(return_value=self.app)
        env = {"GOOGLE_CLOUD_PROJECT":adapter.PROJECT, "FIREBASE_AUTH_EMULATOR_HOST":"", "FIRESTORE_EMULATOR_HOST":""}
        self.enterContext(patch.dict(os.environ, env))
        self.enterContext(patch.dict(sys.modules, {"firebase_admin":self.module}))
        self.enterContext(patch.object(adapter, "time", return_value=NOW))
        self.claims = {"aud":adapter.PROJECT,"iss":adapter.ISSUER,"uid":"owner","sub":"owner",
                       "email_verified":True,"iat":NOW-2,"exp":NOW+10,"auth_time":NOW-20,
                       "firebase":{"sign_in_provider":"password"},"name":"Not needed"}

    def test_no_default_or_wrong_registered_app(self):
        self.assertIsNone(adapter.preview_revoked_firebase_verifier(self.app))
        self.module.get_app.assert_not_called()
        for app in (App(name="other"), App(project="not-preview"), App(timeout=0), App(timeout=True)):
            self.module.get_app.return_value = app
            self.assertIsNone(adapter.preview_revoked_firebase_verifier(app, enabled=True))
        self.module.get_app.return_value = self.app
        self.assertIsNone(adapter.preview_revoked_firebase_verifier(App(), enabled=True))

    def test_invokes_existing_official_adapter_every_time_and_filters_claims(self):
        self.module.auth.verify_id_token.return_value = self.claims
        verify = adapter.preview_revoked_firebase_verifier(self.app, enabled=True)
        for _ in range(2):
            self.assertEqual(verify(TOKEN), {key:self.claims[key] for key in (
                "uid","sub","aud","iss","email_verified","iat","exp","auth_time")})
        self.module.auth.verify_id_token.assert_called_with(TOKEN, app=self.app, check_revoked=True)
        self.assertEqual(self.module.auth.verify_id_token.call_count, 2)

    def test_provider_error_or_invalid_claims_never_return_claims(self):
        verify = adapter.preview_revoked_firebase_verifier(self.app, enabled=True)
        self.module.auth.verify_id_token.side_effect = RuntimeError("private provider detail")
        with self.assertRaisesRegex(PermissionError, "^Firebase verification unavailable$"):
            verify(TOKEN)
        self.module.auth.verify_id_token.side_effect = None
        for key, value in (("sub","neighbor"), ("aud","production"), ("iss","wrong"),
                           ("email_verified",False), ("auth_time",NOW+500), ("exp",NOW),
                           ("firebase",{"tenant":"other"}), ("iat",True)):
            self.module.auth.verify_id_token.return_value = self.claims | {key:value}
            with self.subTest(key=key), self.assertRaises(PermissionError):
                verify(TOKEN)

    def test_wrong_environment_or_bad_token_does_not_call_sdk(self):
        verify = adapter.preview_revoked_firebase_verifier(self.app, enabled=True)
        for name, value in (("GOOGLE_CLOUD_PROJECT","production"), ("FIREBASE_AUTH_EMULATOR_HOST","127.0.0.1:9399"),
                            ("FIRESTORE_EMULATOR_HOST","127.0.0.1:9399")):
            with patch.dict(os.environ,{name:value}), self.assertRaises(PermissionError):
                verify(TOKEN)
        with self.assertRaises(PermissionError):
            verify("not-a-firebase-bearer")
        self.module.auth.verify_id_token.assert_not_called()


if __name__ == "__main__":
    unittest.main()
