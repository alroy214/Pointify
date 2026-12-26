"""Exact protected Regular Render proof client; no token acquisition, logs or writes."""
from base64 import b64decode
from dataclasses import dataclass
from datetime import datetime
from hashlib import sha256
import json
import re
from time import monotonic
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

from firebase_gallery_catalog import Unavailable

AUDIENCE = "urn:pointify:render:preview:regular-gallery-read:v1"
ORIGIN = "https://pointify-expert-preview-backup.onrender.com"
PROOF_ENDPOINT = ORIGIN + "/api/expert/v2/regular/gallery-proof"
ASSETS_ENDPOINT = ORIGIN + "/api/expert/v2/regular/gallery-assets"
BODY_CAP = 512
PREVIEW_BYTES_CAP = 262_144
PROFILE_BYTES_CAP = 2_048
ASSETS_BODY_CAP = ((PREVIEW_BYTES_CAP + 2) // 3 + (PROFILE_BYTES_CAP + 2) // 3) * 4 + 768
_TIMEOUT_SECONDS = 4
_ASSET_TIMEOUT_SECONDS = 10
_STEM = re.compile(r"cursor-[a-f0-9]{64}")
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

    def release_assets_for(self, planner_stem):
        """Use only a separately verified public catalog stem; do not mint metadata."""
        if (self.action != "current" or type(self.png) is not bytes or type(self.profile) is not bytes
                or type(planner_stem) is not str or not _STEM.fullmatch(planner_stem)):
            raise Unavailable()
        return {f"{planner_stem}.png": self.png, f"{planner_stem}.pointify": self.profile}


def _pairs(rows):
    data = {}
    for key, value in rows:
        if key in data:
            raise ValueError("invalid response")
        data[key] = value
    return data


def _hex(value):
    return type(value) is str and _HEX.fullmatch(value) is not None


def _proof(value):
    if type(value) is not dict:
        raise Unavailable()
    if value == {"visibility": "retired"}:
        return RegularProof("retired")
    if (set(value) != {"visibility", "pngSha256", "profileSha256"}
            or value["visibility"] != "current"
            or not _hex(value["pngSha256"]) or not _hex(value["profileSha256"])):
        raise Unavailable()
    return RegularProof("current", value["pngSha256"], value["profileSha256"])


def _fetch_json(stable_id, oidc_token_for_audience, *, assets=False):
    endpoint = ASSETS_ENDPOINT if assets else PROOF_ENDPOINT
    cap = ASSETS_BODY_CAP if assets else BODY_CAP
    seconds = _ASSET_TIMEOUT_SECONDS if assets else _TIMEOUT_SECONDS
    if not _hex(stable_id):
        raise Unavailable()
    try:
        token = oidc_token_for_audience(AUDIENCE)
        if type(token) is not str or not 1 <= len(token) <= 8192 or not _TOKEN.fullmatch(token):
            raise Unavailable()
        req = Request(
            endpoint, method="POST",
            data=json.dumps({"stableId": stable_id}, separators=(",", ":")).encode("ascii"),
            headers={"Authorization": "Bearer " + token, "Content-Type": "application/json",
                     "Accept": "application/json", "Cache-Control": "no-store"},
        )
        deadline = monotonic() + seconds
        with build_opener(ProxyHandler({}), _NoRedirect()).open(req, timeout=seconds) as reply:
            content_type = reply.headers.get_content_type()
            if (reply.status != 200 or reply.geturl() != endpoint
                    or content_type != "application/json" or reply.headers.get("Content-Encoding")):
                raise Unavailable()
            buffer = bytearray()
            while len(buffer) <= cap:
                if monotonic() >= deadline:
                    raise Unavailable()
                chunk = reply.read1(cap + 1 - len(buffer))
                if monotonic() >= deadline:
                    raise Unavailable()
                if not chunk:
                    break
                buffer.extend(chunk)
            raw = bytes(buffer)
        if not 1 <= len(raw) <= cap:
            raise Unavailable()
        return json.loads(raw, object_pairs_hook=_pairs)
    except Exception:
        # No token, endpoint error body, untrusted response, or selector reaches logs.
        raise Unavailable() from None



def fetch_regular_render_proof(stable_id, oidc_token_for_audience):
    """Use the exact Preview origin and request a job token for just this audience."""
    return _proof(_fetch_json(stable_id, oidc_token_for_audience))


def _validate_public_descriptor(value):
    required = {"kind", "stem", "caption", "publishedAt"}
    if type(value) is not dict or set(value) not in (required, required | {"creatorAlias"}):
        raise Unavailable()
    instant = value["publishedAt"]
    alias = value.get("creatorAlias")
    if (value["kind"] != "vector" or value["caption"] != "Vector"
            or type(value["stem"]) is not str or not _STEM.fullmatch(value["stem"])
            or type(instant) is not str
            or not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{9}Z", instant)
            or ("creatorAlias" in value and (type(alias) is not str or not re.fullmatch(r"[a-f0-9]{32}", alias)))):
        raise Unavailable()
    try:
        datetime.fromisoformat(instant[:19])
    except ValueError:
        raise Unavailable() from None


def fetch_regular_render_assets(stable_id, oidc_token_for_audience):
    """Read only the server's coherent exact asset/proof pair; no host or URL input."""
    value = _fetch_json(stable_id, oidc_token_for_audience, assets=True)
    if value == {"visibility": "retired"}:
        return RegularProof("retired"), None, None
    fields = {"visibility", "pngSha256", "profileSha256", "pngBase64", "profileBase64"}
    if type(value) is not dict or set(value) not in (fields, fields | {"descriptor"}):
        raise Unavailable()
    if "descriptor" in value:
        # Validate the deployed wire shape, but this per-item preflight does not publish or rank it.
        _validate_public_descriptor(value["descriptor"])
    proof = _proof({key: value[key] for key in ("visibility", "pngSha256", "profileSha256")})
    if proof.visibility != "current":
        raise Unavailable()

    def decode(field, limit, digest):
        encoded = value[field]
        if type(encoded) is not str or not 1 <= len(encoded) <= ((limit + 2) // 3) * 4:
            raise Unavailable()
        decoded = b64decode(encoded, validate=True)
        if not 1 <= len(decoded) <= limit or sha256(decoded).hexdigest() != digest:
            raise Unavailable()
        return decoded

    try:
        png = decode("pngBase64", PREVIEW_BYTES_CAP, proof.png_digest)
        profile = decode("profileBase64", PROFILE_BYTES_CAP, proof.profile_digest)
    except (ValueError, TypeError):
        raise Unavailable() from None
    return proof, png, profile


def prepare_regular_event(stable_id, oidc_token_for_audience):
    """Digest proof, coherent saved file pair, and latest authoritative proof in order."""
    first = fetch_regular_render_proof(stable_id, oidc_token_for_audience)
    if first.visibility == "retired":
        # Mere invalidation; never interpret this as authority to delete arbitrary files.
        return RegularPreflight("invalidate")
    stored, png, profile = fetch_regular_render_assets(stable_id, oidc_token_for_audience)
    fresh = fetch_regular_render_proof(stable_id, oidc_token_for_audience)
    if fresh.visibility == "retired":
        return RegularPreflight("invalidate")
    if fresh != first or stored != fresh or type(png) is not bytes or type(profile) is not bytes:
        raise Unavailable()
    return RegularPreflight("current", png, profile)


@dataclass(frozen=True, repr=False)
class IncrementalRegularPlan:
    """Pure asset intent only. No upload, deletion, attribution or page change."""
    stem: str
    revision: str
    uploads: tuple
    baseline: tuple


def _incremental_snapshot(stable_id, value):
    # The existing read-only asset response is authoritative only when obtained
    # through its already verified OIDC transport, never from a wake payload.
    fields = {"visibility", "pngSha256", "profileSha256", "pngBase64", "profileBase64", "descriptor"}
    if not _hex(stable_id) or type(value) is not dict or set(value) != fields:
        raise Unavailable()
    proof = _proof({key: value[key] for key in ("visibility", "pngSha256", "profileSha256")})
    descriptor = value["descriptor"]
    _validate_public_descriptor(descriptor)
    stem = "cursor-" + sha256(("pointify-regular-descriptor-stem-v1\n" + stable_id).encode("ascii")).hexdigest()
    if proof.visibility != "current" or descriptor["stem"] != stem:
        raise Unavailable()

    payloads = []
    for field, suffix, digest, limit in (
        ("pngBase64", "png", proof.png_digest, PREVIEW_BYTES_CAP),
        ("profileBase64", "pointify", proof.profile_digest, PROFILE_BYTES_CAP),
    ):
        encoded = value[field]
        if type(encoded) is not str or not 1 <= len(encoded) <= ((limit + 2) // 3) * 4:
            raise Unavailable()
        try:
            blob = b64decode(encoded, validate=True)
        except (TypeError, ValueError):
            raise Unavailable() from None
        if not 1 <= len(blob) <= limit or sha256(blob).hexdigest() != digest:
            raise Unavailable()
        payloads.append((f"{stem}.{suffix}", blob, digest))
    # Content commitment, NOT the Firestore updateTime or an event authorization.
    # The sender must eventually provide this exact server-bound revision; the
    # old wake-only input is not sufficient and intentionally cannot pass here.
    commitment = {"descriptor": descriptor, "pngSha256": proof.png_digest,
                  "profileSha256": proof.profile_digest}
    revision = sha256(json.dumps(commitment, sort_keys=True, separators=(",", ":")).encode("ascii")).hexdigest()
    return stem, revision, tuple(payloads)


def plan_incremental_regular(envelope, captured, fresh, inventory, ledger):
    """Compare independently authenticated exact snapshots; plan create-only pair.

    The caller must obtain captured/fresh through the existing exact read seam,
    not request data. Later integration must recheck baseline and source again
    immediately before a protected write. No page or creator link is modified.
    """
    if (type(envelope) is not dict or set(envelope) != {"schema", "kind", "wake", "revision"}
            or type(envelope["schema"]) is not int or envelope["schema"] != 1
            or envelope["kind"] != "regular" or not _hex(envelope["wake"]) or not _hex(envelope["revision"])):
        raise Unavailable()
    first = _incremental_snapshot(envelope["wake"], captured)
    latest = _incremental_snapshot(envelope["wake"], fresh)
    if first != latest or first[1] != envelope["revision"]:
        raise Unavailable()
    stem, revision, payloads = first
    if type(inventory) is not dict or type(ledger) is not dict or len(inventory) > 512:
        raise Unavailable()
    names = re.compile(r"cursor-[a-f0-9]{64}\.(?:png|pointify)")
    ids = set()
    for name, row in inventory.items():
        if (type(name) is not str or not names.fullmatch(name) or type(row) is not tuple or len(row) != 3
                or type(row[0]) is not int or row[0] <= 0 or row[0] in ids
                or type(row[1]) is not int or not 0 < row[1] <= 2_000_000 or not _hex(row[2])):
            raise Unavailable()
        ids.add(row[0])
    if any(name not in inventory or inventory[name] != row for name, row in ledger.items()):
        raise Unavailable()
    uploads = []
    for name, blob, digest in payloads:
        if name in inventory:
            if inventory[name][1:] != (len(blob), digest):
                raise Unavailable()  # Exact-name conflict: never overwrite.
        else:
            uploads.append((name, blob))
    return IncrementalRegularPlan(stem, revision, tuple(uploads), tuple(sorted(inventory.items())))
