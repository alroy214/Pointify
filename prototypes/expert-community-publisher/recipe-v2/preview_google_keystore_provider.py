"""Opt-in Google-only provider for exact #188. Never starts or installs a JVM."""
from dataclasses import dataclass
import re
from time import time

from visibility_app_proof_demo import PACKAGE, PROJECT, VerifiedAppAttestation

_CERT = re.compile(r"[a-f0-9]{64}")
_NONCE = re.compile(r"[A-Za-z0-9_-]{43}")
_EVIDENCE = re.compile(r"[A-Za-z0-9_-]{1,8192}")
_SERIAL = re.compile(r"[a-f0-9]{1,128}")
_MAX_AGE = 3600
_MAX_SERIALS = 50000


@dataclass(frozen=True, slots=True)
class AuthenticatedGoogleStatus:
    """Produced by the trusted refresh job, never parsed from a request or optional client field."""
    fetched_epoch: int
    revoked_or_suspended_serials: frozenset[str]


def google_keystore_provider(*, enabled=False, approved_signing_digests=(), approved_version_codes=(),
                            authenticated_google_status=None, clock=time):
    """Return the exact #188 injected callable, or None when unavailable.

    #188 currently pins one cert; no implicit key rotation. The deployment controls
    exact authenticated version codes, and identity/authz remain separate in #188.
    """
    if (enabled is not True or not callable(authenticated_google_status) or not callable(clock)
            or type(approved_signing_digests) is not tuple or len(approved_signing_digests) != 1
            or type(approved_signing_digests[0]) is not str or not _CERT.fullmatch(approved_signing_digests[0])
            or type(approved_version_codes) is not tuple or len(approved_version_codes) not in (1, 2)
            or any(type(v) is not int or v < 1 or v >= 2**63 for v in approved_version_codes)
            or len(set(approved_version_codes)) != len(approved_version_codes)):
        return None
    cert = approved_signing_digests[0]
    try:
        import jpype
        if jpype.__version__ != "1.8.1" or not jpype.isJVMStarted():
            return None
        if str(jpype.JClass("java.lang.System").getProperty("java.specification.version")) != "21":
            return None
        factory = jpype.JClass("com.alroy.pointify.preview.keystore.GoogleOnlyVisibilityAttestation")
    except Exception:
        return None

    def verify(evidence, *, expected_nonce):
        if (type(evidence) is not str or not _EVIDENCE.fullmatch(evidence)
                or type(expected_nonce) is not str or not _NONCE.fullmatch(expected_nonce)):
            return None
        try:
            now = int(clock())
            status = authenticated_google_status()
            if (type(status) is not AuthenticatedGoogleStatus or type(status.fetched_epoch) is not int
                    or not 0 <= now - status.fetched_epoch < _MAX_AGE
                    or type(status.revoked_or_suspended_serials) is not frozenset
                    or len(status.revoked_or_suspended_serials) > _MAX_SERIALS
                    or any(type(s) is not str or not _SERIAL.fullmatch(s) for s in status.revoked_or_suspended_serials)):
                return None
            serials = jpype.JArray(jpype.JString)(tuple(status.revoked_or_suspended_serials))
            for version in approved_version_codes:
                result = factory.verify(evidence, expected_nonce, cert, version, now, status.fetched_epoch, serials)
                if result is not None:
                    item = VerifiedAppAttestation(str(result.getProject()), str(result.getPackageName()),
                                                   str(result.getCertSha256()), str(result.getNonce()),
                                                   int(result.getExpiresAt()))
                    if (item.project == PROJECT and item.package == PACKAGE and item.cert_sha256 == cert
                            and item.nonce == expected_nonce and now < item.expires_at <= now + 30):
                        return item
        except Exception:
            pass
        return None
    return verify
