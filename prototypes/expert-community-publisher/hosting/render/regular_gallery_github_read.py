"""Default-off, currently unmounted repository-bound Regular gallery proof read."""
from base64 import b64encode
from hashlib import sha256
import json
import re
from time import monotonic

import jwt

from regular_firestore_contract import (
    MAX_REGULAR_PROFILE_BYTES, PREFIX, read_trusted_regular_stable_asset_descriptor,
    read_trusted_regular_stable_visibility,
)
from expert_media_ingest import MAX_BYTES

ISSUER = "https://token.actions.githubusercontent.com"
JWKS = ISSUER + "/.well-known/jwks"
AUDIENCE = "urn:pointify:render:preview:regular-gallery-read:v1"
REPOSITORY = "alroy214/Pointify"
REPOSITORY_ID = "1485379041"
REF = "refs/heads/main"
WORKFLOW = REPOSITORY + "/.github/workflows/community-gallery-hourly.yml@" + REF
ENVIRONMENT = "pointify-preview-gallery-readonly"
ROUTE = "/api/expert/v2/regular/gallery-proof"
ASSETS_ROUTE = "/api/expert/v2/regular/gallery-assets"

_BEARER = re.compile(r"Bearer ([A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+)")
_HEX = re.compile(r"[a-f0-9]{64}")
_KID = re.compile(r"[A-Za-z0-9_+=/-]{1,160}")
_REQUIRED = {
    "repository": REPOSITORY,
    "repository_id": REPOSITORY_ID,
    "ref": REF,
    "ref_type": "branch",
    "workflow_ref": WORKFLOW,
    "event_name": "workflow_dispatch",
    "environment": ENVIRONMENT,
    "runner_environment": "github-hosted",
}


# x5t is optional JOSE metadata: the canonical base64url form of 20 bytes.
_X5T = re.compile(r"[A-Za-z0-9_-]{26}[AEIMQUYcgkosw048]")


def _verify(raw, jwks, *, audience=AUDIENCE, required=_REQUIRED, diagnostic=None, allow_github_x5t=False):
    def denied(stage, fields=()):
        if diagnostic is not None:
            try:
                diagnostic(stage, fields)
            except Exception:
                pass  # Diagnostics must never alter authorization or public responses.
        return False

    if type(raw) is not str or len(raw) > 8192:
        return denied("header")
    match = _BEARER.fullmatch(raw)
    if match is None:
        return denied("header")
    token = match[1]
    try:
        header = jwt.get_unverified_header(token)
        kid = header.get("kid")
        fields = {"alg", "kid", "typ"}
        if allow_github_x5t is True and "x5t" in header:
            thumbprint = header["x5t"]
            if type(thumbprint) is not str or not _X5T.fullmatch(thumbprint):
                return denied("header")
            fields.add("x5t")  # Metadata only: always select the pinned issuer's JWKS key by kid.
        if (not set(header) <= fields or header.get("alg") != "RS256"
                or type(kid) is not str or not _KID.fullmatch(kid)):
            return denied("header")
    except Exception:
        return denied("header")
    try:
        key = jwks.get_signing_key(kid).key
    except _JwksUnavailable:
        return denied("jwks")
    except Exception:
        return denied("key")
    try:
        claims = jwt.decode(
            token, key, algorithms=["RS256"], audience=audience, issuer=ISSUER,
            options={"require": ["exp", "iat", "nbf", "iss", "aud"], "strict_aud": True},
        )
    except jwt.InvalidSignatureError:
        return denied("signature")
    except jwt.InvalidKeyError:
        return denied("key")
    except jwt.InvalidIssuerError:
        return denied("issuer")
    except jwt.InvalidAudienceError:
        return denied("audience")
    except (jwt.ExpiredSignatureError, jwt.ImmatureSignatureError, jwt.InvalidIssuedAtError):
        return denied("time")
    except jwt.MissingRequiredClaimError as error:
        # These are the verifier's fixed required keys, not token field names from input.
        return denied({"iss": "issuer", "aud": "audience", "iat": "time", "exp": "time",
                       "nbf": "time"}.get(error.claim, "payload"))
    except Exception:
        return denied("payload")
    if (not all(type(claims[field]) is int for field in ("exp", "iat", "nbf"))
            or not 0 < claims["exp"] - claims["iat"] <= 900):
        return denied("time")
    mismatch = tuple(field for field, expected in required.items() if claims.get(field) != expected)
    if mismatch:
        if (diagnostic is not None and claims.get("job_workflow_ref") != required.get("workflow_ref")):
            mismatch += ("job_workflow_ref",)  # Observation only; does not participate in authorization.
        return denied("claims", mismatch)
    return True


def _pairs(rows):
    if len(rows) != 1 or rows[0][0] != "stableId":
        raise ValueError("invalid request")
    return dict(rows)


def _reply(start, status, payload):
    body = json.dumps(payload, separators=(",", ":"), sort_keys=True).encode("ascii")
    start(status, [("Content-Type", "application/json"), ("Cache-Control", "no-store"),
                   ("X-Content-Type-Options", "nosniff"), ("Content-Length", str(len(body)))])
    return [body]


def _valid_proof(payload):
    if type(payload) is not dict:
        return False
    if payload == {"visibility": "retired"}:
        return True
    return (set(payload) == {"visibility", "pngSha256", "profileSha256"}
            and payload["visibility"] == "current"
            and all(type(payload[field]) is str and _HEX.fullmatch(payload[field])
                    for field in ("pngSha256", "profileSha256")))


def _valid_descriptor(record):
    required = {"kind", "stem", "caption", "publishedAt"}
    if type(record) is not dict or set(record) not in (required, required | {"creatorAlias"}):
        return False
    return (
        record["kind"] == "vector" and record["caption"] == "Vector"
        and type(record["stem"]) is str and re.fullmatch(r"cursor-[a-f0-9]{64}", record["stem"]) is not None
        and type(record["publishedAt"]) is str
        and re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{9}Z",
                         record["publishedAt"]) is not None
        and ("creatorAlias" not in record or (
            type(record["creatorAlias"]) is str and re.fullmatch(r"[a-f0-9]{32}", record["creatorAlias"]) is not None))
    )


def _asset_reply(result):
    if result == {"visibility": "retired"}:
        return result
    if type(result) is not dict or set(result) != {"visibility", "pngSha256", "profileSha256", "png", "profile", "descriptor"}:
        raise ValueError("invalid assets")
    proof = {key: result[key] for key in ("visibility", "pngSha256", "profileSha256")}
    if not _valid_proof(proof) or not _valid_descriptor(result["descriptor"]):
        raise ValueError("invalid proof and descriptor")
    png, profile = result["png"], result["profile"]
    if (type(png) is not bytes or not 1 <= len(png) <= MAX_BYTES
            or type(profile) is not bytes or not 1 <= len(profile) <= MAX_REGULAR_PROFILE_BYTES
            or sha256(png).hexdigest() != proof["pngSha256"]
            or sha256(profile).hexdigest() != proof["profileSha256"]):
        raise ValueError("invalid assets")
    return proof | {"pngBase64": b64encode(png).decode("ascii"),
                    "profileBase64": b64encode(profile).decode("ascii"),
                    "descriptor": result["descriptor"]}


def _make_lookup(db, jwks, *, enabled, read_db=None, reviewed_alias_for=None):
    def app(env, start):
        path = env.get("PATH_INFO")
        if (enabled is not True or getattr(db, "prefix", None) != PREFIX
                or path not in (ROUTE, ASSETS_ROUTE) or env.get("REQUEST_METHOD") != "POST"
                or env.get("QUERY_STRING", "")):
            return _reply(start, "404 Not Found", {"status": "not_found"})
        if not _verify(env.get("HTTP_AUTHORIZATION"), jwks):
            return _reply(start, "403 Forbidden", {"status": "forbidden"})
        try:
            length = env.get("CONTENT_LENGTH", "")
            if (type(length) is not str or not re.fullmatch(r"[1-9][0-9]?", length)
                    or int(length) > 96 or env.get("CONTENT_TYPE") != "application/json"
                    or env.get("HTTP_TRANSFER_ENCODING") or env.get("HTTP_CONTENT_ENCODING")):
                raise ValueError("invalid request")
            frame = env["wsgi.input"].read(int(length))
            if len(frame) != int(length):
                raise ValueError("invalid request")
            payload = json.loads(frame, object_pairs_hook=_pairs)
            if type(payload) is not dict or type(payload["stableId"]) is not str or not _HEX.fullmatch(payload["stableId"]):
                raise ValueError("invalid request")
        except (KeyError, OSError, TypeError, ValueError):
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        try:
            active_db = read_db() if read_db is not None else db
            if getattr(active_db, "prefix", None) != PREFIX:
                raise ValueError("invalid reader")
            if path == ASSETS_ROUTE:
                stable_id = payload["stableId"]
                # A reviewed private selector is optional, never supplied in a request.
                hint = reviewed_alias_for(stable_id) if reviewed_alias_for is not None else None
                proof = _asset_reply(read_trusted_regular_stable_asset_descriptor(
                    active_db, stable_id, creator_alias_hint=hint, enabled=True,
                ))
            else:
                proof = read_trusted_regular_stable_visibility(active_db, payload["stableId"], enabled=True)
                if not _valid_proof(proof):
                    raise ValueError("invalid proof")
        except Exception:
            return _reply(start, "503 Service Unavailable", {"status": "unavailable"})
        return _reply(start, "200 OK", proof)
    return app


class _JwksUnavailable(ValueError):
    pass


class _FixedGithubKeys:
    """Pin a bounded cached issuer key-set; unknown kid must not force a fetch."""
    def __init__(self):
        self.client = jwt.PyJWKClient(JWKS, cache_jwk_set=True, lifespan=60, timeout=4)
        self.retry_at = 0

    def get_signing_key(self, kid):
        if monotonic() < self.retry_at:
            raise _JwksUnavailable()
        try:
            keys = self.client.get_signing_keys()
        except Exception:
            self.retry_at = monotonic() + 15
            raise _JwksUnavailable() from None
        matching = [key for key in keys if key.key_id == kid]
        if len(matching) != 1:
            raise ValueError("key not available")
        return matching[0]


def make_github_regular_gallery_read(db, *, enabled=False, read_db=None, reviewed_alias_for=None):
    """Factory only; exporting this function does not mount or enable the gate."""
    jwks = _FixedGithubKeys() if enabled is True else None
    return _make_lookup(db, jwks, enabled=enabled, read_db=read_db, reviewed_alias_for=reviewed_alias_for)
