"""Unmounted, owner-writer-only selected native Regular gallery proof."""
from base64 import b64encode
from hashlib import sha256
import json
import re
from time import monotonic

from creator_portfolio_guest import _opaque, _regular_rows
from creator_portfolio_enrollment import resolve_creator_enrollment
from firestore_server import gallery_deadline_scope
from regular_firestore_contract import (
    MAX_REGULAR_PROFILE_BYTES, PREFIX, read_current_regular_catalog_assets,
)
from regular_gallery_github_library import WRITER_AUDIENCE, WRITER_CLAIMS
from regular_gallery_github_read import _FixedGithubKeys, _reply, _valid_descriptor, _verify
from expert_media_ingest import MAX_BYTES

ROUTE = "/api/expert/v2/gallery/library-selected-regular"
_HEX = re.compile(r"[a-f0-9]{64}")
_ALIAS = re.compile(r"[a-f0-9]{32}")
_STEM = re.compile(r"cursor-[a-f0-9]{64}")
_MAX_REQUEST = 1600
# Existing owner writer privileged read cap; no per-item budget resets.
_READ_SECONDS = 40


def _canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode("ascii")


def _pairs(items):
    result = dict(items)
    if len(result) != len(items):
        raise ValueError("invalid request")
    return result


def _valid(value, pattern):
    return type(value) is str and pattern.fullmatch(value) is not None


def _targets(data):
    if (type(data) is not dict or set(data) != {"schema", "creatorAlias", "targets"}
            or type(data["schema"]) is not int or data["schema"] != 1
            or not _valid(data["creatorAlias"], _ALIAS)
            or type(data["targets"]) is not list or not 1 <= len(data["targets"]) <= 4):
        raise ValueError("invalid selection")
    rows = data["targets"]
    fields = {"id": _ALIAS, "stem": _STEM, "pngSha256": _HEX, "profileSha256": _HEX}
    for row in rows:
        if (type(row) is not dict or set(row) != fields.keys()
                or any(not _valid(row[key], pattern) for key, pattern in fields.items())):
            raise ValueError("invalid selection")
    for key in ("id", "stem"):
        if len({row[key] for row in rows}) != len(rows):
            raise ValueError("duplicate selection")
    if [row["stem"] for row in rows] != sorted(row["stem"] for row in rows):
        raise ValueError("selection order")
    return rows


def _request(env):
    raw = env.get("CONTENT_LENGTH")
    if (env.get("REQUEST_METHOD") != "POST" or env.get("QUERY_STRING", "")
            or env.get("CONTENT_TYPE") != "application/json" or env.get("HTTP_TRANSFER_ENCODING")
            or env.get("HTTP_CONTENT_ENCODING") or type(raw) is not str or not raw.isascii()
            or not raw.isdecimal() or len(raw) > 4 or not 1 <= int(raw) <= _MAX_REQUEST):
        raise ValueError("invalid request")
    body = env["wsgi.input"].read(int(raw))
    if type(body) is not bytes or len(body) != int(raw):
        raise ValueError("invalid request")
    data = json.loads(body.decode("ascii"), object_pairs_hook=_pairs)
    _targets(data)
    return data


def _public_row(target, asset):
    if (type(asset) is not dict or set(asset) != {
            "visibility", "pngSha256", "profileSha256", "png", "profile", "descriptor"}
            or asset["visibility"] != "current"):
        raise ValueError("unavailable")
    row = asset["descriptor"]
    if (not _valid_descriptor(row) or set(row) != {"kind", "stem", "caption", "publishedAt"}
            or row["stem"] != target["stem"] or row["caption"] != "Vector"):
        raise ValueError("unavailable")
    output = {"id": target["id"], "row": row}
    for kind, limit in (("png", MAX_BYTES), ("profile", MAX_REGULAR_PROFILE_BYTES)):
        content, digest = asset[kind], target[kind + "Sha256"]
        if (type(content) is not bytes or not 1 <= len(content) <= limit
                or asset[kind + "Sha256"] != digest or sha256(content).hexdigest() != digest):
            raise ValueError("unavailable")
        output[kind + "Sha256"] = digest
        output[kind + "Base64"] = b64encode(content).decode("ascii")
    return output


def read_selected_regular(db, request, *, clock=monotonic):
    """One transaction, one enrolled alias, only selected native asset proofs."""
    targets = _targets(request)
    if getattr(db, "prefix", None) != PREFIX:
        raise ValueError("unavailable")
    alias = request["creatorAlias"]
    deadline = clock() + _READ_SECONDS

    def check():
        if clock() >= deadline:
            raise TimeoutError("unavailable")

    def read(tx):
        check()
        scope = resolve_creator_enrollment(db, tx, alias)
        if scope.alias != alias:
            raise ValueError("unavailable")
        # Include absent/hidden slots in collision detection, but never fetch
        # their assets. Only current eligible rows can satisfy a selection.
        selected = {}
        for target in targets:
            matches = [scope.uid + "_" + str(slot) for slot in range(1, 11)
                       if _opaque(scope, "regular", scope.uid + "_" + str(slot)) == target["id"]]
            if len(matches) != 1 or matches[0] in selected:
                raise ValueError("unavailable")
            selected[matches[0]] = target
        eligible = {}
        for ident, version, published in _regular_rows(db, tx, scope, check):
            if ident in selected:
                if ident in eligible:
                    raise ValueError("unavailable")
                eligible[ident] = (version, published)
        if set(eligible) != set(selected):
            raise ValueError("unavailable")
        rows = []
        for ident, target in selected.items():
            check()
            version, published = eligible[ident]
            # Native proof checks owner generation, erasure/visibility fences,
            # original receipt, source revision, stable reverse, and bytes.
            # No legacy fallback or unrelated canonical reads.
            asset = read_current_regular_catalog_assets(
                db, tx, ident, source_version=version, published_at=published,
            )
            rows.append(_public_row(target, asset))
        rows.sort(key=lambda row: row["row"]["stem"])
        meta = [{key: value for key, value in row.items() if key not in {"pngBase64", "profileBase64"}}
                for row in rows]
        manifest = {"schema": 1, "kind": "selected-regular", "creatorAlias": alias, "rows": meta}
        revision = sha256(_canonical(manifest)).hexdigest()
        check()
        return manifest | {"revision": revision, "rows": rows}, []

    result = db.transact(read, read_only=True)
    check()
    return result


def _make_selected(db_factory, jwks, *, enabled=False):
    def app(env, start):
        if enabled is not True or env.get("PATH_INFO") != ROUTE:
            return _reply(start, "404 Not Found", {"status": "not_found"})
        # Existing protected owner writer identity only; readonly or event
        # writer audiences are intentionally not accepted on this new route.
        if not _verify(env.get("HTTP_AUTHORIZATION"), jwks, audience=WRITER_AUDIENCE,
                       required=WRITER_CLAIMS, allow_github_x5t=True):
            return _reply(start, "403 Forbidden", {"status": "forbidden"})
        try:
            request = _request(env)
        except Exception:
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        try:
            with gallery_deadline_scope(monotonic() + _READ_SECONDS):
                result = read_selected_regular(db_factory(), request)
        except Exception:
            return _reply(start, "503 Service Unavailable", {"status": "unavailable"})
        return _reply(start, "200 OK", result)
    return app


def make_github_selected_regular(db_factory, *, enabled=False):
    """Factory only: no deployment wiring, settings or new credentials."""
    return _make_selected(db_factory, _FixedGithubKeys() if enabled is True else None, enabled=enabled)
