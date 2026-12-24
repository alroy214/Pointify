"""Read-only typed Regular event planning; intentionally no release or repository writes.

A future separately reviewed per-wake ledger CAS and promotion lane is required.
Never fall back to the whole-library wake, infer retirement, or publish from this plan.
"""
from base64 import b64decode
from dataclasses import dataclass
from hashlib import sha256
import json
import os
import re
from time import monotonic
from urllib.request import ProxyHandler, Request, build_opener

from firebase_gallery_catalog import Unavailable
from library_release_assets import valid_github_job_bearer, NoRedirect, LibraryRelease
from prepare_regular_gallery_workflow import _mint_job_token
from publish_github_gallery import GitHub
from refresh_managed_public_cursor_library import (
    _ledger_ids, _row_identity,
)
from regular_render_gallery_preflight import _NoRedirect, _TOKEN, _pairs
from stage_event_cursor_library_workflow import AUDIENCE, EVENT_IDENTITY

ENDPOINT = "https://pointify-expert-preview-backup.onrender.com/api/expert/v2/gallery/library-current-regular-event"
FLAG = "POINTIFY_LIBRARY_TYPED_EVENT_PLAN_ENABLED"
HEX = re.compile(r"[a-f0-9]{64}")
ALIAS = re.compile(r"[a-f0-9]{32}")
STEM = re.compile(r"cursor-[a-f0-9]{64}")
COMMIT = re.compile(r"[a-f0-9]{40}")
MAX_BODY = 400_000
MAX_PNG = 262_144
MAX_PROFILE = 2_048
COLORS = frozenset("Black Charcoal Slate Silver White Ivory Red Coral Amber Gold Olive Emerald Mint Teal Aqua Blue Navy Violet Lavender Rose Brown".split())
# Exact native creator_portfolio_enrollment.HANDLE with public @ prefix.
CREATOR_NAME = re.compile(r"@(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|velvet)"
                          r"_(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}")
SHAPES = frozenset(("Arrow", "Classic Arrow", "Slim Arrow", "Link Hand", "Text Beam", "Dot", "Ring", "Diamond", "Triangle", "Cross", "Modern DeX"))


def _require(ok):
    if not ok:
        raise Unavailable()


def _matches(value, pattern):
    return type(value) is str and pattern.fullmatch(value) is not None


def _json(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode("ascii")


def _hash(value):
    return sha256(_json(value)).hexdigest()


def decode_typed_event(raw):
    _require(type(raw) is str and raw.isascii() and 0 < len(raw) <= 768)
    value = json.loads(raw, object_pairs_hook=_pairs)
    _require(type(value) is dict and set(value) == {"creatorAlias", "publicationId", "event"}
             and _json(value).decode("ascii") == raw)
    alias, publication, event = value["creatorAlias"], value["publicationId"], value["event"]
    _require(_matches(alias, ALIAS) and _matches(publication, ALIAS) and type(event) is dict
             and set(event) == {"schema", "kind", "wake", "revision", "fence", "visibility", "commitment"}
             and type(event["schema"]) is int and event["schema"] == 2
             and event["kind"] == "regular" and event["visibility"] == "current"
             and type(event["revision"]) is int and 1 <= event["revision"] < 2 ** 53
             and all(_matches(event[k], HEX) for k in ("wake", "fence", "commitment")))
    _require(event["wake"] == _hash({"domain": "pointify-public-regular-event-v2",
                                    "creatorAlias": alias, "publicationId": publication}))
    return value


def _asset(value, label, limit):
    encoded, expected = value[label + "Base64"], value[label + "Sha256"]
    _require(type(encoded) is str and 1 <= len(encoded) <= ((limit + 2) // 3) * 4 and _matches(expected, HEX))
    blob = b64decode(encoded, validate=True)
    _require(1 <= len(blob) <= limit and sha256(blob).hexdigest() == expected)
    return blob


def validate_receipt(raw, value):
    wire = decode_typed_event(raw)
    expected = {"schema", "kind", "locator", "event", "metadata", "pngSha256", "pngBase64", "profileSha256", "profileBase64"}
    _require(type(value) is dict and set(value) == expected and type(value["schema"]) is int
             and value["schema"] == 2 and value["kind"] == "current-regular-event"
             and _json(value["event"]) == _json(wire["event"]) and value["locator"] == wire["event"]["wake"])
    meta = value["metadata"]
    _require(type(meta) is dict and set(meta) == {"kind", "stem", "title", "namePolicy", "creatorAlias",
                                                "creatorName", "publicationId", "publishedAt"}
             and meta["kind"] == "vector" and _matches(meta["stem"], STEM)
             and meta["creatorAlias"] == wire["creatorAlias"] and meta["publicationId"] == wire["publicationId"]
             and meta["namePolicy"] == "regular-color-shape-v1"
             and type(meta["title"]) is str and meta["title"] in {c + " " + s for c in COLORS for s in SHAPES}
             and _matches(meta["creatorName"], CREATOR_NAME)
             and _matches(meta["publishedAt"], re.compile(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{9}Z")))
    png, profile = _asset(value, "png", MAX_PNG), _asset(value, "profile", MAX_PROFILE)
    commitment = _hash({"domain": "pointify-gallery-content-v2", "kind": "regular",
                        "png": value["pngSha256"], "recipeOrProfile": value["profileSha256"],
                        "publicMetadata": _hash(meta)})
    _require(commitment == wire["event"]["commitment"])
    return _json(meta), png, profile


def _read_receipt(raw, token):
    decode_typed_event(raw)
    _require(type(token) is str and 1 <= len(token) <= 8192 and _TOKEN.fullmatch(token))
    req = Request(ENDPOINT, method="POST", data=raw.encode("ascii"), headers={
        "Authorization": "Bearer " + token, "Content-Type": "application/json",
        "Accept": "application/json", "Cache-Control": "no-store",
    })
    deadline = monotonic() + 50
    with build_opener(ProxyHandler({}), _NoRedirect()).open(req, timeout=45) as reply:
        lengths = reply.headers.get_all("Content-Length", [])
        _require(reply.status == 200 and reply.geturl() == ENDPOINT
                 and reply.headers.get_content_type() == "application/json"
                 and not reply.headers.get_all("Content-Encoding") and not reply.headers.get_all("Transfer-Encoding")
                 and len(lengths) == 1 and lengths[0].isascii() and lengths[0].isdecimal()
                 and 0 < int(lengths[0]) <= MAX_BODY)
        expected = int(lengths[0])
        body = bytearray()
        while len(body) < expected:
            _require(monotonic() < deadline)
            chunk = reply.read1(min(65_536, expected - len(body)))
            _require(type(chunk) is bytes and 0 < len(chunk) <= expected - len(body) and monotonic() < deadline)
            body.extend(chunk)
        _require(not reply.read(1) and monotonic() < deadline)
    return validate_receipt(raw, json.loads(body, object_pairs_hook=_pairs))


@dataclass(frozen=True, repr=False)
class CreatePlan:
    stem: str
    receipt: tuple
    baseline: tuple


def plan_current_create(raw, read_receipt, read_baseline):
    """No writes: reject an already managed, partial, unledgered or conflicting target.

    A different incarnation/previous wake requires a future single-identity ledger;
    this planner therefore cannot authorize promotion even when a stem is absent.
    """
    decode_typed_event(raw)
    first = read_receipt()
    meta = json.loads(first[0], object_pairs_hook=_pairs)
    stem = meta["stem"]
    initial = read_baseline()
    pages, creators, ledger_body, release_id, inventory = initial
    _require(type(pages) is dict and type(creators) is dict and type(ledger_body) is str
             and type(release_id) is int and release_id > 0 and type(inventory) is dict and len(inventory) <= 512)
    ledger = _ledger_ids(ledger_body, release_id, frozenset(pages))
    _require(all(inventory.get(name) == identity for name, identity in ledger.items()))
    _require(stem not in pages and all(stem not in page for page in creators.values())
             and all(stem + suffix not in inventory and stem + suffix not in ledger for suffix in (".png", ".pointify")))
    _require(first == read_receipt() and initial == read_baseline() and first == read_receipt())
    return CreatePlan(stem, first, initial)


class ReadOnlyRelease(LibraryRelease):
    """Only fixed library release reads. No managed retirement method exists here."""
    def _call(self, method, url, data=None, content_type="application/json"):
        _require(method == "GET" and data is None)
        return super()._call(method, url, data, content_type)

    def upload_asset(self, *args, **kwargs):
        raise Unavailable()


def plan_from_workflow(env):
    _require(env.get(FLAG) == "1" and not env.get("POINTIFY_LIBRARY_WAKE")
             and all(env.get(k) == v for k, v in EVENT_IDENTITY.items()))
    raw, commit, github_token = env.get("POINTIFY_LIBRARY_EVENT"), env.get("GITHUB_SHA"), env.get("GH_TOKEN")
    decode_typed_event(raw)
    _require(_matches(commit, COMMIT) and env.get("GITHUB_WORKFLOW_SHA") == commit
             and valid_github_job_bearer(github_token))
    token = _mint_job_token(env, AUDIENCE)
    # Import the existing exact typed ledger/candidate validator lazily (it imports this wire module).
    from stage_typed_regular_candidate import TypedEventCandidate, plan_create

    class ReadOnlyGitHub(GitHub):
        def __init__(self, bearer, sha):
            super().__init__(bearer, sha)
            self.http = build_opener(ProxyHandler({}), NoRedirect())

        def call(self, method, path, **kwargs):
            _require(method == "GET" and kwargs.get("data") is None and not kwargs.get("upload"))
            return super().call(method, path, **kwargs)

    wake = decode_typed_event(raw)["event"]["wake"]
    candidate = TypedEventCandidate(ReadOnlyGitHub(github_token, commit), commit, wake)
    release = ReadOnlyRelease(github_token)

    def baseline():
        candidate.assert_current_main()
        context = candidate.read_event_context()
        release_id = release.release_id()
        rows = release.list_assets(release_id)
        inventory = dict(_row_identity(row) for row in rows.values())
        _require(inventory.keys() == rows.keys() and len({v[0] for v in inventory.values()}) == len(inventory))
        candidate.assert_current_main()
        _require(release.release_id() == release_id)
        return commit, context, release_id, inventory

    first = _read_receipt(raw, token)
    initial = baseline()
    pinned, context, release_id, inventory = initial
    _require(pinned == commit and len(inventory) <= 512)
    result = plan_create(raw, first, context, inventory, release_id)
    _require(first == _read_receipt(raw, token) and initial == baseline()
             and first == _read_receipt(raw, token))
    # Do not stage, upload, create a PR or emit receipt bytes.
    return result


def main():
    try:
        plan_from_workflow(os.environ)
    except Exception:
        raise SystemExit("Typed Regular event plan unavailable. No gallery writes were attempted.") from None
    print("One current Regular create plan verified; no assets, ledger or repository files were written.")


if __name__ == "__main__":
    main()
