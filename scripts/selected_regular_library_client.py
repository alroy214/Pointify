"""Exact owner-protected selected Regular witness; never a whole-library bundle."""
from base64 import b64decode, b64encode
from dataclasses import dataclass
from hashlib import sha256
import json
import re
from time import monotonic
from urllib.error import HTTPError, URLError
from urllib.request import ProxyHandler, Request, build_opener

from library_release_assets import HEX, LIMIT, STEM, Unavailable
from prepare_regular_gallery_workflow import _mint_job_token
from read_public_cursor_library import ORIGIN
from regular_render_gallery_preflight import _NoRedirect, _TOKEN, _pairs
from verify_public_cursor_library_workflow import _VERIFY_SECONDS, _SOCKET_SECONDS

ROUTE = ORIGIN + "/api/expert/v2/gallery/library-selected-regular"
OPAQUE = re.compile(r"[a-f0-9]{32}")
MAX_TARGETS = 4
MAX_RESPONSE = 8 * (((LIMIT + 2) // 3) * 4) + 32_768
SELECTED_DIAGNOSTICS = frozenset("render-selected-" + label for label in (
    "token", "deadline", "http", "url", "content-type", "content-encoding", "content-length",
    "body", "short-body", "trailing-body", "timeout", "transport", "payload", "proof-changed",
))


class SelectedUnavailable(Unavailable):
    def __init__(self, reason):
        self.reason = reason if reason in SELECTED_DIAGNOSTICS else "render-selected-payload"
        super().__init__(self.reason)


def _canonical(obj):
    return json.dumps(obj, sort_keys=True, ensure_ascii=True, separators=(",", ":")).encode("ascii")


def request_for(alias, selected):
    if (type(alias) is not str or OPAQUE.fullmatch(alias) is None or type(selected) is not dict
            or not 1 <= len(selected) <= MAX_TARGETS):
        raise Unavailable()
    targets = []
    ids = set()
    for stem, triple in sorted(selected.items()):
        if (type(stem) is not str or STEM.fullmatch(stem) is None or type(triple) is not tuple
                or len(triple) != 3 or any(type(value) is not str or HEX.fullmatch(value) is None
                                          for value in triple[:2])
                or type(triple[2]) is not str or OPAQUE.fullmatch(triple[2]) is None or triple[2] in ids):
            raise Unavailable()
        png, profile, ident = triple
        ids.add(ident)
        targets.append({"id": ident, "stem": stem, "pngSha256": png, "profileSha256": profile})
    return {"schema": 1, "creatorAlias": alias, "targets": targets}


@dataclass(frozen=True, repr=False)
class SelectedRegularProof:
    alias: str
    revision: str
    rows: tuple
    assets: dict


def _image(encoded, digest):
    if type(encoded) is not str or not 1 <= len(encoded) <= ((LIMIT + 2) // 3) * 4:
        raise Unavailable()
    try:
        payload = b64decode(encoded, validate=True)
    except ValueError:
        raise Unavailable() from None
    if (not 1 <= len(payload) <= LIMIT or b64encode(payload).decode("ascii") != encoded
            or sha256(payload).hexdigest() != digest):
        raise Unavailable()
    return payload


def decode_selected(body, *, alias, selected):
    expected = request_for(alias, selected)["targets"]
    if type(body) is not bytes or not 1 <= len(body) <= MAX_RESPONSE:
        raise Unavailable()
    try:
        raw = json.loads(body.decode("ascii"), object_pairs_hook=_pairs)
    except (TypeError, ValueError, UnicodeError):
        raise Unavailable() from None
    if (type(raw) is not dict or set(raw) != {"schema", "kind", "creatorAlias", "revision", "rows"}
            or type(raw["schema"]) is not int or raw["schema"] != 1 or raw["kind"] != "selected-regular"
            or raw["creatorAlias"] != alias or type(raw["revision"]) is not str
            or HEX.fullmatch(raw["revision"]) is None or type(raw["rows"]) is not list
            or len(raw["rows"]) != len(expected)):
        raise Unavailable()
    metadata, payloads, public_rows = [], {}, []
    for target, entry in zip(expected, raw["rows"], strict=True):
        if (type(entry) is not dict or set(entry) != {"id", "row", "pngSha256", "profileSha256", "pngBase64", "profileBase64"}
                or any(entry[key] != target[key] for key in ("id", "pngSha256", "profileSha256"))):
            raise Unavailable()
        row = entry["row"]
        if (type(row) is not dict or set(row) != {"kind", "stem", "caption", "publishedAt"}
                or row["kind"] != "vector" or row["stem"] != target["stem"] or row["caption"] != "Vector"
                or type(row["publishedAt"]) is not str or not row["publishedAt"]):
            raise Unavailable()
        stem = row["stem"]
        payloads[stem + ".png"] = _image(entry["pngBase64"], entry["pngSha256"])
        payloads[stem + ".pointify"] = _image(entry["profileBase64"], entry["profileSha256"])
        metadata.append({key: entry[key] for key in ("id", "row", "pngSha256", "profileSha256")})
        public_rows.append(dict(row))
    proof = {"schema": 1, "kind": "selected-regular", "creatorAlias": alias, "rows": metadata}
    if sha256(_canonical(proof)).hexdigest() != raw["revision"]:
        raise Unavailable()
    return SelectedRegularProof(alias, raw["revision"], tuple(public_rows), payloads)


def _post_selected(token, body, *, deadline):
    def fail(label):
        raise SelectedUnavailable("render-selected-" + label)

    if type(token) is not str or not 1 <= len(token) <= 8192 or _TOKEN.fullmatch(token) is None:
        fail("token")
    remaining = deadline - monotonic()
    if remaining <= 0:
        fail("deadline")
    request = Request(ROUTE, method="POST", data=body, headers={
        "Authorization": "Bearer " + token, "Accept": "application/json",
        "Content-Type": "application/json", "Cache-Control": "no-store",
    })
    try:
        with build_opener(ProxyHandler({}), _NoRedirect()).open(request, timeout=min(remaining, _SOCKET_SECONDS)) as reply:
            if reply.status != 200:
                fail("http")
            if reply.geturl() != ROUTE:
                fail("url")
            if reply.headers.get_content_type() != "application/json":
                fail("content-type")
            if reply.headers.get_all("Content-Encoding"):
                fail("content-encoding")
            lengths = reply.headers.get_all("Content-Length", [])
            encodings = reply.headers.get_all("Transfer-Encoding", [])
            if (len(lengths) > 1 or (lengths and encodings)
                    or (encodings and (len(encodings) != 1 or encodings[0].strip().lower() != "chunked"))):
                fail("content-length")
            if lengths:
                text = lengths[0]
                if not text.isascii() or not text.isdecimal() or len(text) > 8 or not 1 <= int(text) <= MAX_RESPONSE:
                    fail("content-length")
                advertised = int(text)
            else:
                advertised = None
            result = bytearray()
            while len(result) <= MAX_RESPONSE:
                if monotonic() >= deadline:
                    fail("deadline")
                chunk = reply.read1(min(65_536, MAX_RESPONSE + 1 - len(result)))
                if monotonic() >= deadline:
                    fail("deadline")
                if type(chunk) is not bytes or len(chunk) > 65_536:
                    fail("body")
                if not chunk:
                    if not result or (advertised is not None and len(result) != advertised):
                        fail("short-body")
                    return bytes(result)
                result.extend(chunk)
                if advertised is not None and len(result) > advertised:
                    fail("trailing-body")
            fail("content-length")
    except HTTPError:
        fail("http")
    except TimeoutError:
        fail("timeout")
    except URLError as error:
        fail("timeout" if isinstance(error.reason, TimeoutError) else "transport")
    except OSError:
        fail("transport")


def open_selected_session(env, *, alias, selected, job_identity, audience, note=lambda _: None):
    if any(env.get(key) != value for key, value in job_identity.items()):
        raise Unavailable()
    body = _canonical(request_for(alias, selected))
    deadline = monotonic() + _VERIFY_SECONDS
    note("oidc-request")
    token = _mint_job_token(env, audience)

    def read():
        note("render-selected-proof")
        try:
            return decode_selected(_post_selected(token, body, deadline=deadline), alias=alias, selected=selected)
        except SelectedUnavailable as error:
            note(error.reason)
            raise Unavailable() from None
        except (Unavailable, TypeError, ValueError, KeyError):
            note("render-selected-payload")
            raise Unavailable() from None

    return read(), read
