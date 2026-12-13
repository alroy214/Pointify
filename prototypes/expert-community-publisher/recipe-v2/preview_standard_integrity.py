"""Unmounted Standard Play Integrity verifier for the existing Preview visibility issuer."""
from base64 import b64decode, urlsafe_b64encode
from hashlib import sha256
from hmac import compare_digest
import re

from visibility_app_proof_demo import PACKAGE, PROJECT, VerifiedAppAttestation

PLAY_INTEGRITY_SCOPE = "https://www.googleapis.com/auth/playintegrity"
DECODE_URL = "https://playintegrity.googleapis.com/v1/" + PACKAGE + ":decodeIntegrityToken"
_DOMAIN = b"pointify-preview-native-visibility-v1\x00"
_CHALLENGE = re.compile(r"[A-Za-z0-9_-]{43}")
_EVIDENCE = re.compile(r"[A-Za-z0-9._-]{1,8192}")
_CERT = re.compile(r"[a-f0-9]{64}")
_DIGEST = re.compile(r"[A-Za-z0-9_-]{43}=?")
_VERSION = re.compile(r"[1-9][0-9]{0,9}")
_MILLIS = re.compile(r"[1-9][0-9]{12}")
MAX_VERDICT_AGE_MS = 30_000


def _text(value, pattern):
    return type(value) is str and pattern.fullmatch(value) is not None


def preview_visibility_request_hash(challenge):
    """Standard SDK requestHash: exact SHA-256 challenge digest, base64url without padding."""
    if not _text(challenge, _CHALLENGE):
        raise ValueError("invalid Preview attestation challenge")
    # #188's durable record binds this nonce to the exact bearer, owner and action/revision.
    # Don't mix credentials or personal data into provider-visible input.
    return urlsafe_b64encode(sha256(_DOMAIN + challenge.encode("ascii")).digest()).decode("ascii").rstrip("=")


def _expected_certificate(digests, expected_hex):
    # Do not silently accept alternate or rotated signing certificates.
    if type(digests) is not list or len(digests) != 1 or not _text(digests[0], _DIGEST):
        return False
    encoded = digests[0].rstrip("=")
    raw = b64decode(encoded + "=", altchars=b"-_", validate=True)
    return (len(raw) == 32 and urlsafe_b64encode(raw).decode("ascii").rstrip("=") == encoded
            and compare_digest(raw, bytes.fromhex(expected_hex)))


def make_preview_standard_integrity_verifier(*, decode_google=None, registered_cert_sha256=None,
                                             approved_version_codes=None, clock_ms=None):
    """Return #188's verify_registered_app dependency; absent config leaves the feature off.

    decode_google is a trusted server-only adapter to the official authenticated
    Google decode endpoint. It takes the fixed URL and opaque token, and returns
    that response's parsed JSON; never deserialize caller-supplied verdicts.
    There is intentionally no ADC lookup, networking, SDK registration or route here.
    """
    if (not callable(decode_google) or not callable(clock_ms) or not _text(registered_cert_sha256, _CERT)
            or type(approved_version_codes) is not frozenset or not 1 <= len(approved_version_codes) <= 8
            or not all(_text(version, _VERSION) for version in approved_version_codes)):
        return None

    def verify(evidence, *, expected_nonce):
        if not _text(evidence, _EVIDENCE) or not _text(expected_nonce, _CHALLENGE):
            return None
        try:
            response = decode_google(DECODE_URL, evidence)
            if type(response) is not dict or set(response) != {"tokenPayloadExternal"}:
                return None
            payload = response["tokenPayloadExternal"]
            if type(payload) is not dict or "testingDetails" in payload:
                return None
            request, app, device = (payload.get(key) for key in (
                "requestDetails", "appIntegrity", "deviceIntegrity"))
            if any(type(item) is not dict for item in (request, app, device)):
                return None
            digest, stamp = request.get("requestHash"), request.get("timestampMillis")
            now = clock_ms()
            if (request.get("requestPackageName") != PACKAGE or "nonce" in request
                    or type(digest) is not str
                    or not compare_digest(digest, preview_visibility_request_hash(expected_nonce))
                    or not _text(stamp, _MILLIS) or type(now) is not int
                    or not 0 <= now - int(stamp) < MAX_VERDICT_AGE_MS):
                return None
            if (app.get("appRecognitionVerdict") != "PLAY_RECOGNIZED" or app.get("packageName") != PACKAGE
                    or app.get("versionCode") not in approved_version_codes
                    or not _expected_certificate(app.get("certificateSha256Digest"), registered_cert_sha256)):
                return None
            labels = device.get("deviceRecognitionVerdict")
            if type(labels) is not list or len(labels) > 8 or "MEETS_DEVICE_INTEGRITY" not in labels:
                return None
            expires_at = (int(stamp) + MAX_VERDICT_AGE_MS) // 1000
            if now // 1000 >= expires_at:
                return None
            # Existing #188 still rechecks revocation, current owner and durable challenge scope,
            # and uses the shorter of all expiry times. Do not use Google licensing as user identity.
            return VerifiedAppAttestation(PROJECT, PACKAGE, registered_cert_sha256, expected_nonce, expires_at)
        except Exception:
            # Do not propagate credentials, verdicts or provider-specific details to callers.
            return None

    return verify
