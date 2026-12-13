import io
import json
import unittest

from account_visibility_transport import ROUTE
from preview_google_keystore_provider import google_keystore_provider
from preview_visibility_native_ingress import CHALLENGE_ROUTE, ISSUE_ROUTE, PreviewVisibilityNativeIngress
from test_preview_native_visibility_function import NativeVisibilityFunctionTest


class IngressFixture(NativeVisibilityFunctionTest):
    def attestation(self, evidence, *, expected_nonce):
        return super().attestation(evidence.replace("synthetic-provider-", "synthetic-provider.", 1),
                                   expected_nonce=expected_nonce)

    def request(self, path, fields, *, mount=None, bearer="owner-token", trusted_tls=True, proof=None):
        body = fields if type(fields) is bytes else json.dumps(fields).encode("ascii")
        env = {"PATH_INFO":path, "REQUEST_METHOD":"POST", "CONTENT_TYPE":"application/json",
               "CONTENT_LENGTH":str(len(body)), "HTTP_AUTHORIZATION":"Bearer " + bearer,
               "wsgi.input":io.BytesIO(body)}
        if trusted_tls:
            env["fixture_trusted_tls"] = self.tls_marker
        if proof is not None:
            env["HTTP_X_POINTIFY_APP_PROOF"] = proof
        received = []
        out = b"".join((mount or self.mount)(env, lambda state, headers: received.append((state, dict(headers)))))
        self.assertEqual(received[0][1]["Cache-Control"], "no-store")
        return int(received[0][0].split()[0]), json.loads(out)

    def test_scope_and_explicit_mutation(self):
        self.tls_marker = object()
        self.mount = PreviewVisibilityNativeIngress(
            self.service, enabled=True, trusted_https=lambda env:env.get("fixture_trusted_tls") is self.tls_marker)
        hide = {"action":"hide", "expectedRevision":"0"}
        self.assertEqual(self.request(CHALLENGE_ROUTE, hide, mount=PreviewVisibilityNativeIngress())[0], 503)
        self.assertEqual(self.request(CHALLENGE_ROUTE, hide, trusted_tls=False)[0], 403)
        self.assertEqual(self.request(CHALLENGE_ROUTE, b'{"action":"hide","action":"hide","expectedRevision":"0"}')[0], 400)
        self.assertEqual(self.request(CHALLENGE_ROUTE, {"action":"hide", "expectedRevision":0})[0], 400)
        challenge_status, challenge_body = self.request(CHALLENGE_ROUTE, hide)
        self.assertEqual(challenge_status, 200)
        self.assertEqual(challenge_body.keys(), {"challenge"})
        nonce = challenge_body["challenge"]
        finish = hide | {"challenge":nonce, "evidence":"synthetic-provider-" + nonce}
        self.assertEqual(self.request(ISSUE_ROUTE, finish | {"uid":"unaccepted"})[0], 400)
        status, result = self.request(ISSUE_ROUTE, finish)
        self.assertEqual(status, 200)
        self.assertEqual(result.keys(), {"ticket"})
        self.assertEqual(self.status(), "published")
        self.assertEqual(self.request(ISSUE_ROUTE, finish)[0], 403)
        self.assertEqual(self.request(ROUTE, {"hidden":True, "expectedRevision":"0"}, proof=result["ticket"]),
                         (200, {"hidden":True, "revision":"1"}))
        self.assertEqual(self.request(ROUTE, {"hidden":True, "expectedRevision":"0"}, proof=result["ticket"])[0], 403)
        restore = {"action":"restore", "expectedRevision":"1"}
        nonce = self.request(CHALLENGE_ROUTE, restore)[1]["challenge"]
        ticket = self.request(ISSUE_ROUTE, restore | {"challenge":nonce, "evidence":"synthetic-provider-" + nonce})[1]["ticket"]
        self.assertEqual(self.request(ROUTE, {"hidden":False, "expectedRevision":"1"}, proof=ticket),
                         (200, {"hidden":False, "revision":"2"}))


class ProviderClosedFixture(unittest.TestCase):
    def test_default_or_missing_dependencies_do_not_load_jvm(self):
        valid = {"approved_signing_digests":("ab"*32,), "approved_version_codes":(7,),
                 "authenticated_google_status":lambda:None}
        self.assertIsNone(google_keystore_provider(**valid))
        self.assertIsNone(google_keystore_provider(enabled=True, approved_signing_digests=("ab"*32,"cd"*32),
                                                    approved_version_codes=(7,), authenticated_google_status=lambda:None))
        self.assertIsNone(google_keystore_provider(enabled=True, approved_signing_digests=("ab"*32,),
                                                    approved_version_codes=(True,), authenticated_google_status=lambda:None))
        self.assertIsNone(google_keystore_provider(enabled=True, approved_signing_digests=("ab"*32,),
                                                    approved_version_codes=(7,)))
        self.assertIsNone(google_keystore_provider(enabled=True, **valid))


if __name__ == "__main__":
    suite = unittest.TestSuite([
        IngressFixture("test_scope_and_explicit_mutation"),
        ProviderClosedFixture("test_default_or_missing_dependencies_do_not_load_jvm"),
    ])
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    if not result.wasSuccessful() or result.skipped or result.testsRun != 2:
        raise SystemExit(1)
