"""Explicit Preview-only Firebase revocation via existing Google Auth and Requests."""
from dataclasses import dataclass
import base64
import json
from time import monotonic, time
from typing import Callable
import re

from preview_visibility_firebase_admin import _BEARER, _live_context, verified_preview_claims
from visibility_app_proof_demo import PROJECT

IDENTITY_TOOLKIT_SCOPE = "https://www.googleapis.com/auth/identitytoolkit"
CERT_URL = ("https://www.googleapis.com/robot/v1/metadata/x509"
            "/securetoken@system.gserviceaccount.com")
LOOKUP_URL = f"https://identitytoolkit.googleapis.com/v1/projects/{PROJECT}/accounts:lookup"
_KEY_ID = re.compile(r"[A-Za-z0-9_-]{1,128}")
_ACCESS = re.compile(r"[A-Za-z0-9_.~-]{1,8192}")
_SECONDS = re.compile(r"0|[1-9][0-9]{0,18}")
_MAX_JSON = 65536
_MAX_CERTIFICATES = 32
_MAX_SECONDS = 5


@dataclass(frozen=True, slots=True)
class PreviewIdentityToolkitAuthority:
    """Reviewed host authority supplies an OAuth token with only this declared scope.

    No request or configuration flag constructs this object. The host must
    separately prove the principal's Preview-project lookup permission and scope.
    Refresh/credential lifecycle is owned by that authority, not this adapter.
    """
    project: str
    scope: str
    access_token: Callable[[], str]


def _unique_fields(pairs):
    result = {}
    for name, value in pairs:
        if name in result:
            raise ValueError("duplicate JSON field")
        result[name] = value
    return result


def _header_kid(bearer):
    raw = bearer.split(".", 1)[0]
    head = json.loads(base64.urlsafe_b64decode(raw + "=" * (-len(raw) % 4)),
                      object_pairs_hook=_unique_fields)
    if (type(head) is not dict or head.get("alg") != "RS256"
            or not isinstance(head.get("kid"), str) or not _KEY_ID.fullmatch(head["kid"])
            or set(head).intersection(("jku", "x5u", "jwk", "crit"))):
        raise ValueError("invalid Firebase key header")
    return head["kid"]


def _get_json(session, method, url, *, headers=None, payload=None):
    if (method, url) not in (("GET", CERT_URL), ("POST", LOOKUP_URL)):
        raise ValueError("unapproved Firebase transport")
    deadline = monotonic() + _MAX_SECONDS
    headers = {"Accept": "application/json", "Accept-Encoding": "identity", **(headers or {})}
    with session.request(method, url, headers=headers, json=payload, allow_redirects=False,
                         stream=True, timeout=(2, 2)) as response:
        if (response.status_code != 200
                or response.headers.get("Content-Type", "").split(";", 1)[0].lower() != "application/json"
                or response.headers.get("Content-Encoding", "identity").lower() != "identity"):
            raise PermissionError("Firebase transport unavailable")
        result = bytearray()
        for chunk in response.iter_content(chunk_size=4096):
            if monotonic() > deadline or len(result) + len(chunk) > _MAX_JSON:
                raise PermissionError("Firebase transport exceeded bound")
            result.extend(chunk)
        if monotonic() > deadline or not result:
            raise PermissionError("Firebase transport exceeded bound")
    # Reject malformed or ambiguous replies before treating them as authority.
    return json.loads(result.decode("utf-8"), object_pairs_hook=_unique_fields)


def _checked_lookup(payload, uid, iat):
    rows = payload.get("users") if type(payload) is dict else None
    if type(rows) is not list or len(rows) != 1 or type(rows[0]) is not dict:
        raise PermissionError("Firebase account unavailable")
    user = rows[0]
    # Identity Toolkit omits default disabled/validSince fields for normal accounts.
    if user.get("localId") != uid or user.get("disabled", False) is not False or "tenantId" in user:
        raise PermissionError("Firebase account unavailable")
    floor = user.get("validSince", "0")
    if type(floor) is not str or not _SECONDS.fullmatch(floor) or iat < int(floor):
        raise PermissionError("Firebase account unavailable")


def preview_rest_firebase_verifier(authority=None, *, enabled=False):
    if (enabled is not True or not _live_context() or type(authority) is not PreviewIdentityToolkitAuthority
            or authority.project != PROJECT or authority.scope != IDENTITY_TOOLKIT_SCOPE
            or not callable(authority.access_token)):
        return None
    try:
        from google.oauth2.id_token import verify_firebase_token
        from requests import Session
    except ImportError:
        return None

    def verify(bearer):
        if (not _live_context() or type(bearer) is not str
                or not 1 <= len(bearer) <= 8192 or not _BEARER.fullmatch(bearer)):
            raise PermissionError("Firebase verification unavailable")
        try:
            kid = _header_kid(bearer)
            with Session() as session:
                # Do not pick up ambient proxy credentials, netrc, or environment routing.
                session.trust_env = False

                def certificates(url, method="GET"):
                    if url != CERT_URL or method != "GET":
                        raise ValueError("unapproved Firebase certificate transport")
                    certs = _get_json(session, "GET", CERT_URL)
                    if (type(certs) is not dict or "keys" in certs or not 1 <= len(certs) <= _MAX_CERTIFICATES
                            or kid not in certs):
                        raise ValueError("invalid Firebase certificates")
                    if any(type(value) is not str or len(value) > 5000
                           or not value.startswith("-----BEGIN CERTIFICATE-----")
                           or not _KEY_ID.fullmatch(key) for key, value in certs.items()):
                        raise ValueError("invalid Firebase certificates")
                    # An X.509 map cannot trigger Google Auth's optional PyJWT/JWK network path.
                    return _CertificateReply(json.dumps(certs).encode("utf-8"))

                claims = verify_firebase_token(bearer, certificates, audience=PROJECT, clock_skew_in_seconds=0)
                # Google Auth preserves the signed sub. Firebase Admin adds uid from sub.
                if type(claims) is not dict or claims.get("uid", claims.get("sub")) != claims.get("sub"):
                    raise ValueError("invalid Firebase identity")
                verified = verified_preview_claims(claims | {"uid":claims.get("sub")}, int(time()))
                token = authority.access_token()
                if type(token) is not str or not _ACCESS.fullmatch(token) or token == bearer:
                    raise PermissionError("Firebase verification unavailable")
                account = _get_json(session, "POST", LOOKUP_URL,
                                    headers={"Authorization":"Bearer " + token},
                                    payload={"localId":[verified["uid"]]})
                _checked_lookup(account, verified["uid"], verified["iat"])
                if int(time()) >= verified["exp"]:
                    raise PermissionError("Firebase verification unavailable")
                return verified
        except Exception:
            raise PermissionError("Firebase verification unavailable") from None

    return verify


@dataclass(frozen=True, slots=True)
class _CertificateReply:
    data: bytes
    status: int = 200
