"""Synthetic decoder only: exercises Google REST shapes, never calls Google."""
from base64 import urlsafe_b64encode
from hashlib import sha256
import os
import unittest

from preview_standard_integrity import (
    DECODE_URL, MAX_VERDICT_AGE_MS, make_preview_standard_integrity_verifier, preview_visibility_request_hash,
)
from visibility_app_proof_demo import PACKAGE, PROJECT, VerifiedAppAttestation

NOW = 1_800_000_000_000
CERT = "a" * 64
VERSION = "100502"
NONCE = "A" * 43
CIPHER = "opaque.google.token"


def encoded_cert(cert):
    return urlsafe_b64encode(bytes.fromhex(cert)).decode("ascii").rstrip("=")


def response(challenge=NONCE, *, stamp=NOW - 1_000, cert=CERT, version=VERSION):
    return {"tokenPayloadExternal": {
        "requestDetails": {
            "requestPackageName": PACKAGE, "requestHash": preview_visibility_request_hash(challenge),
            "timestampMillis": str(stamp),
        },
        "appIntegrity": {
            "appRecognitionVerdict": "PLAY_RECOGNIZED",
            "packageName": PACKAGE,
            "certificateSha256Digest": [encoded_cert(cert)],
            "versionCode": version,
        },
        "deviceIntegrity": {"deviceRecognitionVerdict": ["MEETS_DEVICE_INTEGRITY"]},
        "accountDetails": {"appLicensingVerdict": "UNLICENSED"},
    }}


class PreviewStandardIntegrityTest(unittest.TestCase):
    def setUp(self):
        self.calls = []
        self.payload = response()

    def decode(self, url, token):
        self.assertEqual(url, "https://playintegrity.googleapis.com/v1/com.alroy.pointify.preview:decodeIntegrityToken")
        self.assertEqual(token, CIPHER)
        self.calls.append(token)
        return self.payload

    def build(self, **overrides):
        options = dict(decode_google=self.decode, registered_cert_sha256=CERT,
                       approved_version_codes=frozenset({VERSION}), clock_ms=lambda: NOW)
        return make_preview_standard_integrity_verifier(**(options | overrides))

    def check_verdict(self, verifier=None, nonce=NONCE, token=CIPHER):
        return (verifier or self.build())(token, expected_nonce=nonce)

    def test_missing_approval_dependencies_are_not_a_verifier(self):
        for opts in ({"decode_google": None}, {"registered_cert_sha256": ""},
                     {"approved_version_codes": {VERSION}}, {"approved_version_codes": frozenset()},
                     {"approved_version_codes": frozenset({"001"})}, {"clock_ms": None}):
            self.assertIsNone(self.build(**opts))
        self.assertEqual(self.calls, [])

    def test_exact_google_fields_and_expiry_are_mapped_to_existing_attestation(self):
        expected_hash = urlsafe_b64encode(sha256(b"pointify-preview-native-visibility-v1\x00" +
                                                NONCE.encode("ascii")).digest()).decode().rstrip("=")
        self.assertEqual(preview_visibility_request_hash(NONCE), expected_hash)
        self.assertEqual(self.check_verdict(), VerifiedAppAttestation(
            PROJECT, PACKAGE, CERT, NONCE, (NOW - 1000 + MAX_VERDICT_AGE_MS) // 1000))
        self.assertEqual(self.calls, [CIPHER])

    def test_wrong_scope_or_timestamp_never_returns_evidence(self):
        for key, value in (("requestHash", preview_visibility_request_hash("B" * 43)),
                           ("requestPackageName", "com.alroy.pointify"), ("nonce", "classical-token"),
                           ("timestampMillis", str(NOW + 1)), ("timestampMillis", str(NOW - MAX_VERDICT_AGE_MS)),
                           ("timestampMillis", NOW - 1), ("timestampMillis", " " + str(NOW))):
            with self.subTest(key=key, value=value):
                self.payload = response()
                self.payload["tokenPayloadExternal"]["requestDetails"][key] = value
                self.assertIsNone(self.check_verdict())
        self.payload = response()
        self.assertIsNone(self.check_verdict(nonce="invalid"))
        self.assertIsNone(self.check_verdict(token="token with spaces"))

    def test_unknown_package_signer_version_or_recognition_denied(self):
        for key, value in (("packageName", "com.alroy.pointify"),
                           ("certificateSha256Digest", [encoded_cert("b" * 64)]),
                           ("certificateSha256Digest", [encoded_cert(CERT), encoded_cert("b" * 64)]),
                           ("certificateSha256Digest", [CERT]),
                           ("versionCode", "100503"), ("versionCode", 100502),
                           ("appRecognitionVerdict", "UNRECOGNIZED_VERSION"),
                           ("appRecognitionVerdict", "UNEVALUATED")):
            with self.subTest(key=key, value=value):
                self.payload = response()
                self.payload["tokenPayloadExternal"]["appIntegrity"][key] = value
                self.assertIsNone(self.check_verdict())

    def test_testing_replayed_incomplete_and_decoder_failure_denied(self):
        self.payload["tokenPayloadExternal"]["testingDetails"] = {"isTestingResponse": True}
        self.assertIsNone(self.check_verdict())
        self.payload = {"tokenPayloadExternal": {"requestDetails": {}}}
        self.assertIsNone(self.check_verdict())
        self.payload = response()
        self.payload["tokenPayloadExternal"]["deviceIntegrity"]["deviceRecognitionVerdict"] = ["MEETS_VIRTUAL_INTEGRITY"]
        self.assertIsNone(self.check_verdict())
        def unavailable(*_):
            raise TimeoutError("synthetic provider unavailable")
        self.assertIsNone(self.check_verdict(verifier=self.build(decode_google=unavailable)))


@unittest.skipUnless(os.getenv("FIRESTORE_EMULATOR_HOST"), "requires disposable loopback demo Firestore")
class PreviewStandardIntegrityIssuerTest(unittest.TestCase):
    def test_scoped_provider_runs_in_exact_revocation_and_atomic_visibility_issuer(self):
        import test_preview_native_visibility_function as source
        fixture = source.NativeVisibilityFunctionTest("test_two_instances_review_hide_restore_atomic_receipt_and_no_neighbor")
        fixture.setUp()
        accepted = {}
        def decode(url, token):
            if url != DECODE_URL or token not in accepted:
                raise PermissionError
            return accepted.pop(token)
        verifier = make_preview_standard_integrity_verifier(
            decode_google=decode, registered_cert_sha256=CERT, approved_version_codes=frozenset({VERSION}),
            clock_ms=lambda: fixture.now * 1000)
        service = fixture.build(verify_registered_app=verifier)
        args = dict(bearer="owner-token", action="hide", revision="0")
        challenge = service.challenge(**args)
        accepted[CIPHER] = response(challenge, stamp=fixture.now * 1000)
        ticket = service.issue(**args, challenge=challenge, evidence=CIPHER)
        payload = {"hidden": True, "expectedRevision": "0"}
        fixture.revoked = True
        self.assertEqual(fixture.call(service=service, proof=ticket, payload=payload)[0], 403)
        fixture.revoked = False
        self.assertEqual(fixture.call(service=service, proof=ticket, payload=payload)[0], 200)
        self.assertEqual(fixture.call(service=service, proof=ticket, payload=payload)[0], 403)
        self.assertEqual(fixture.status(source.DB), "published")


if __name__ == "__main__":
    unittest.main()
