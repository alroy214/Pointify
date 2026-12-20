"""Exact protected Regular Render proof client; no token acquisition, logs or writes."""
from dataclasses import dataclass
from hashlib import sha256
import json
import re
from time import monotonic
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

from firebase_gallery_catalog import Unavailable

AUDIENCE = "urn:pointify:render:preview:regular-gallery-read:v1"
ORIGIN = "https://pointify-expert-preview-backup.onrender.com"
PROOF_ENDPOINT = ORIGIN + "/api/expert/v2/regular/gallery-proof"
BODY_CAP = 512
PREVIEW_BYTES_CAP = 262_144
PROFILE_BYTES_CAP = 64_000
_TIMEOUT_SECONDS = 4
_HEX = re.compile(r"[a-f0-9]{64}")
_TOKEN = re.compile(r"[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+")


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


@dataclass(frozen=True, repr=False)
class RegularProof:
    visibility: str
    png_digest: str | None = None
    profile_digest: str | None = None


@dataclass(frozen=True, repr=False)
class RegularPreflight:
    """Preparation-only result, not an authority to mutate GitHub."""
    action: str
    png: bytes | None = None
    profile: bytes | None = None


def _pairs(rows):
    data = {}
    for key, value in rows:
        if key in data:
            raise ValueError("invalid response")
        data[key] = value
    return data


def _hex(value):
    return type(value) is str and _HEX.fullmatch(value) is not None


def _proof(raw):
    value = json.loads(raw, object_pairs_hook=_pairs)
    if type(value) is not dict:
        raise Unavailable()
    if value == {"visibility": "retired"}:
        return RegularProof("retired")
    if (set(value) != {"visibility", "pngSha256", "profileSha256"}
            or value["visibility"] != "current"
            or not _hex(value["pngSha256"]) or not _hex(value["profileSha256"])):
        raise Unavailable()
    return RegularProof("current", value["pngSha256"], value["profileSha256"])


def fetch_regular_render_proof(stable_id, oidc_token_for_audience):
    """Use the exact existing Preview origin and request a job token for just this audience."""
    if not _hex(stable_id):
        raise Unavailable()
    try:
        token = oidc_token_for_audience(AUDIENCE)
        if type(token) is not str or not 1 <= len(token) <= 8192 or not _TOKEN.fullmatch(token):
            raise Unavailable()
        req = Request(
            PROOF_ENDPOINT, method="POST",
            data=json.dumps({"stableId": stable_id}, separators=(",", ":")).encode("ascii"),
            headers={"Authorization": "Bearer " + token, "Content-Type": "application/json",
                     "Accept": "application/json", "Cache-Control": "no-store"},
        )
        deadline = monotonic() + _TIMEOUT_SECONDS
        with build_opener(ProxyHandler({}), _NoRedirect()).open(req, timeout=_TIMEOUT_SECONDS) as reply:
            content_type = reply.headers.get_content_type()
            if (reply.status != 200 or reply.geturl() != PROOF_ENDPOINT
                    or content_type != "application/json" or reply.headers.get("Content-Encoding")):
                raise Unavailable()
            buffer = bytearray()
            while len(buffer) <= BODY_CAP:
                if monotonic() >= deadline:
                    raise Unavailable()
                chunk = reply.read1(BODY_CAP + 1 - len(buffer))
                if monotonic() >= deadline:
                    raise Unavailable()
                if not chunk:
                    break
                buffer.extend(chunk)
            raw = bytes(buffer)
        if not 1 <= len(raw) <= BODY_CAP:
            raise Unavailable()
        return _proof(raw)
    except Exception:
        # No token, endpoint error body, untrusted response, or selector reaches logs.
        raise Unavailable() from None


def prepare_regular_event(stable_id, oidc_token_for_audience, load_verified_assets=None):
    """Gate actual review preparation; neither an event payload nor old cache is authority.

    The optional loader is for an already scoped, independently verified exact asset
    source. Until that trusted transport is reviewed/enabled, leave it unset: a
    positive digest proof by itself cannot supply a publishable candidate.
    """
    proof = fetch_regular_render_proof(stable_id, oidc_token_for_audience)
    if proof.visibility == "retired":
        # Mere invalidation; never interpret this as authority to delete arbitrary files.
        return RegularPreflight("invalidate")
    if not callable(load_verified_assets):
        raise Unavailable()
    try:
        files = load_verified_assets(stable_id, proof)
    except Exception:
        raise Unavailable() from None
    if type(files) is not tuple or len(files) != 2:
        raise Unavailable()
    png, profile = files
    if (type(png) is not bytes or not 1 <= len(png) <= PREVIEW_BYTES_CAP
            or type(profile) is not bytes or not 1 <= len(profile) <= PROFILE_BYTES_CAP
            or sha256(png).hexdigest() != proof.png_digest
            or sha256(profile).hexdigest() != proof.profile_digest):
        raise Unavailable()
    fresh = fetch_regular_render_proof(stable_id, oidc_token_for_audience)
    if fresh.visibility == "retired":
        return RegularPreflight("invalidate")
    if fresh != proof:
        raise Unavailable()
    return RegularPreflight("current", png, profile)
