"""Unmounted, read-only inventory for ONE reviewed public creator alias, Regular only.

Future protected owner workflow only. Existing creator transport and source
seams; no alias enumeration, new DB permissions, local title, or private
identifier leaves this module. The existing inventory is metadata-only; the
separate unmounted owner-writer recovery returns one proved canonical public pair.
"""
from base64 import b64encode
from dataclasses import dataclass, field
from hashlib import sha256
from hmac import digest
import json
import re
from time import monotonic

from creator_portfolio_enrollment import ALIAS, HANDLE, PREFIX, resolve_creator_enrollment
from creator_portfolio_guest import _opaque, _regular_rows
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_library_legacy_assets import read_legacy_assets
from firebase_library_legacy_witness import (
    _capture_tx_source, read_legacy_public_regular_witness, read_public_legacy_vector,
    verify_legacy_public_guest,
)
from firestore_server import gallery_deadline_scope, gallery_read_deadline
from regular_firestore_contract import MAX_REGULAR_PROFILE_BYTES, read_current_regular_catalog_assets
from expert_media_ingest import MAX_BYTES

HEX = re.compile(r"[a-f0-9]{64}")
STEM = re.compile(r"cursor-[a-f0-9]{64}")
KINDS = frozenset(("native-regular", "legacy-regular"))
MAX_ROWS = 10
MAX_TARGETS = 4
MAX_FILE = 2_000_000
# Do not increase the current protected private authority allowance.
SECONDS = 40


@dataclass(frozen=True, repr=False)
class _Candidate:
    kind: str
    public_id: str
    internal_id: str = field(repr=False)
    version: str = field(repr=False)
    published: str | None = field(repr=False)


def _valid(value, pattern):
    return type(value) is str and pattern.fullmatch(value) is not None


def _request(alias, revision, targets):
    if not _valid(alias, ALIAS) or type(targets) is not tuple or len(targets) > MAX_TARGETS:
        raise Unavailable()
    if not targets:
        if revision is not None:
            raise Unavailable()
        return ()
    if not _valid(revision, HEX):
        raise Unavailable()
    keys = []
    for row in targets:
        if (type(row) is not dict or set(row) != {"type", "publicId"}
                or type(row["type"]) is not str or row["type"] not in KINDS
                or not _valid(row["publicId"], ALIAS)):
            raise Unavailable()
        keys.append((row["type"], row["publicId"]))
    if len({key[0] for key in keys}) != 1 or len({key[1] for key in keys}) != len(keys):
        raise Unavailable()
    return tuple(sorted(keys))


def _binding_kind(head, stable):
    if head is None and stable is None:
        return "legacy-regular"
    if head is not None and stable is not None:
        return "native-regular"
    return None


def _revision(scope, evidence):
    # A distinct opaque per-creator candidate fence, not a global authority
    # revision. Includes current source/binding versions and current enrollment
    # generation. Scope's private HMAC key and raw versions never leave here.
    wire = json.dumps(["pointify-creator-inventory-scope-v1", scope.alias,
                       scope.generation, sorted(evidence)], separators=(",", ":"), ensure_ascii=True).encode("ascii")
    return digest(scope.cursor_key, wire, "sha256").hex()


def _enumerate(db, tx, alias, check):
    scope = resolve_creator_enrollment(db, tx, alias)
    candidates, evidence, unresolved = {}, [], 0
    for ident, version, published in _regular_rows(db, tx, scope, check):
        check()
        stable_key = sha256(("pointify-regular-private-slot-v1\n" + ident).encode("ascii")).hexdigest()
        head, stable = db.read(tx, ("regularGalleryHeads", ident), ("regularGalleryStableSlots", stable_key),
                               mask=["schema"], require_complete=True)
        public = _opaque(scope, "regular", ident)
        kind = _binding_kind(head, stable)
        evidence.append([public, kind or "unresolved", version, published,
                         head.version if head is not None else "", stable.version if stable is not None else ""])
        if kind is None:
            unresolved += 1
            continue
        if public in candidates:
            raise Unavailable()
        candidates[public] = _Candidate(kind, public, ident, version, published)
    if len(evidence) > MAX_ROWS or len({e[0] for e in evidence}) != len(evidence):
        raise Unavailable()
    check()
    return scope, candidates, _revision(scope, evidence), unresolved


def _selected(candidates, keys):
    result = []
    for kind, public in keys:
        row = candidates.get(public)
        if row is None or row.kind != kind:
            raise Unavailable()
        result.append(row)
    return tuple(result)


def _public_candidate(scope, row):
    return {"type": row.kind, "creatorAlias": scope.alias, "publicId": row.public_id}


def _proof(scope, row, revision, stem, png, profile, png_hex, profile_hex):
    if (not _valid(stem, STEM) or not _valid(png_hex, HEX) or not _valid(profile_hex, HEX)
            or type(png) is not bytes or type(profile) is not bytes
            or not 1 <= len(png) <= MAX_FILE or not 1 <= len(profile) <= MAX_FILE
            or sha256(png).hexdigest() != png_hex or sha256(profile).hexdigest() != profile_hex):
        raise Unavailable()
    return dict(_public_candidate(scope, row), status="verified", revision=revision, stem=stem,
                pngSha256=png_hex, profileSha256=profile_hex, pngSize=len(png), profileSize=len(profile))


def _regular(scope, row, revision, asset):
    if (asset.get("visibility") != "current" or type(asset.get("descriptor")) is not dict
            or asset["descriptor"].get("kind") != "vector"
            or row.published is None or timestamp(asset["descriptor"]["publishedAt"]) != timestamp(row.published)):
        raise Unavailable()
    return _proof(scope, row, revision, asset["descriptor"].get("stem"), asset.get("png"), asset.get("profile"),
                  asset.get("pngSha256"), asset.get("profileSha256"))


def _recovery_target(alias, revision, target):
    fields = {"type", "publicId", "stem", "pngSha256", "profileSha256"}
    if (type(target) is not dict or set(target) != fields or not _valid(target["stem"], STEM)
            or not _valid(target["pngSha256"], HEX) or not _valid(target["profileSha256"], HEX)):
        raise Unavailable()
    keys = ({"type": target["type"], "publicId": target["publicId"]},)
    _request(alias, revision, keys)
    return keys


def _recovery_name(scope):
    name = scope.public_name
    if type(name) is not str or not name.startswith("@") or HANDLE.fullmatch(name[1:]) is None:
        raise Unavailable()
    return name


def _exact_recovery_row(scope, proof, asset, target):
    # All target metadata must match the same current native/legacy receipt and
    # exact canonical bytes already checked by _regular/_proof. No reconstruction.
    if (any(proof[key] != value for key, value in target.items())
            or not 1 <= proof["pngSize"] <= min(MAX_FILE, MAX_BYTES)
            or not 1 <= proof["profileSize"] <= min(MAX_FILE, MAX_REGULAR_PROFILE_BYTES)):
        raise Unavailable()
    name = _recovery_name(scope)
    # Same authenticated source transaction as the exact bytes/proof. Preserve the
    # reviewed inventory revision and bind the current enrolled name to this target.
    wire = json.dumps([proof["creatorAlias"], proof["revision"], target, name],
                      sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode("ascii")
    return proof | {"creatorName": name, "creatorCommitment": sha256(wire).hexdigest(),
                    "pngBase64": b64encode(asset["png"]).decode("ascii"),
                    "profileBase64": b64encode(asset["profile"]).decode("ascii")}


def read_creator_inventory_scope(db, alias, *, expected_revision=None, targets=(), clock=monotonic,
                                 _recovery=None):
    """One authenticated reviewed alias only; caller must enforce owner workflow gate.

    Candidate results are not exact asset evidence. Native and legacy use existing
    receipt/sidecar and independent guest brackets. Expert is deliberately outside
    this lane: no runQuery or broader access. No global completion or writes.
    """
    keys = _request(alias, expected_revision, targets)
    if _recovery is not None and targets != _recovery_target(alias, expected_revision, _recovery):
        raise Unavailable()
    if getattr(db, "prefix", None) != PREFIX:
        raise Unavailable()
    deadline = clock() + SECONDS
    shared = gallery_read_deadline()
    if shared is not None:
        deadline = min(deadline, shared)

    def check():
        if clock() >= deadline:
            raise Unavailable()

    def discover(tx):
        return _enumerate(db, tx, alias, check), []

    def projected(scope, row, revision, asset):
        proof = _regular(scope, row, revision, asset)
        return proof if _recovery is None else _exact_recovery_row(scope, proof, asset, _recovery)

    def run():
        before_legacy = {}
        before_name = None
        if not keys or keys[0][0] == "legacy-regular":
            scope, candidates, revision, unresolved = db.transact(discover, read_only=True)
            if not keys:
                return {"schema": 1, "kind": "creator-regular-candidate-scope", "creatorAlias": alias,
                        "completeWithinRegular": True, "revision": revision, "unresolvedCount": unresolved,
                        "rows": [_public_candidate(scope, row) for row in sorted(candidates.values(), key=lambda r: (r.kind, r.public_id))]}
            if revision != expected_revision:
                raise Unavailable()
            if _recovery is not None:
                before_name = _recovery_name(scope)
            for row in _selected(candidates, keys):
                check()
                if row.kind == "legacy-regular":
                    before_legacy[row.internal_id] = read_public_legacy_vector(row.internal_id)
        def selected_read(tx):
            scope, candidates, revision, _ = _enumerate(db, tx, alias, check)
            if revision != expected_revision:
                raise Unavailable()
            if before_name is not None and _recovery_name(scope) != before_name:
                raise Unavailable()
            proofs, post_legacy = [], []
            for row in _selected(candidates, keys):
                check()
                if row.kind == "native-regular":
                    asset = read_current_regular_catalog_assets(db, tx, row.internal_id,
                              source_version=row.version, published_at=row.published)
                    proofs.append(projected(scope, row, revision, asset))
                elif row.kind == "legacy-regular":
                    source = _capture_tx_source(db, tx, row.internal_id)
                    if (source.version != row.version or source.published_at is None
                            or timestamp(source.published_at) != timestamp(row.published)):
                        raise Unavailable()
                    witness = read_legacy_public_regular_witness(db, tx, source, guest_read=before_legacy.get)
                    if witness is None:
                        raise Unavailable()
                    asset = read_legacy_assets(db, tx, witness)
                    if asset.get("profile") != witness.profile or asset.get("profileSha256") != witness.profile_sha256:
                        raise Unavailable()
                    proofs.append(projected(scope, row, revision, asset))
                    post_legacy.append((source, witness))
                else:
                    raise Unavailable()
            return (proofs, post_legacy), []
        proofs, post_legacy = db.transact(selected_read, read_only=True)
        for source, prior in post_legacy:
            check()
            if verify_legacy_public_guest(source) != prior:
                raise Unavailable()
        check()
        kind = "creator-regular-exact-proof-scope" if _recovery is None else "creator-regular-exact-recovery-asset"
        return {"schema": 1, "kind": kind, "creatorAlias": alias,
                "revision": expected_revision, "rows": proofs}

    with gallery_deadline_scope(deadline):
        return run()

# Mounted only by the separate exact Preview read-only runtime gate.
ROUTE = "/api/expert/v2/gallery/library-creator-regular-inventory"
MAX_REQUEST = 1024


def _pairs(items):
    if len({key for key, _ in items}) != len(items):
        raise Unavailable()
    return dict(items)


def _request_body(env):
    length = env.get("CONTENT_LENGTH")
    if (env.get("REQUEST_METHOD") != "POST" or env.get("QUERY_STRING", "")
            or env.get("CONTENT_TYPE") != "application/json"
            or env.get("HTTP_CONTENT_ENCODING") or env.get("HTTP_TRANSFER_ENCODING")
            or type(length) is not str or not length.isascii() or not length.isdecimal()
            or len(length) > 4 or not 1 <= int(length) <= MAX_REQUEST):
        raise Unavailable()
    raw = env["wsgi.input"].read(int(length))
    if type(raw) is not bytes or len(raw) != int(length):
        raise Unavailable()
    return json.loads(raw.decode("ascii"), object_pairs_hook=_pairs)


def _parse_request(env, reviewed_alias):
    data = _request_body(env)
    if (type(data) is not dict or set(data) != {"schema", "creatorAlias", "expectedRevision", "targets"}
            or type(data["schema"]) is not int or data["schema"] != 1
            or data["creatorAlias"] != reviewed_alias or type(data["targets"]) is not list):
        raise Unavailable()
    targets = tuple(data["targets"])
    _request(reviewed_alias, data["expectedRevision"], targets)
    return data["expectedRevision"], targets


def _make_inventory(db_factory, jwks, *, enabled=False, reviewed_alias=None):
    from regular_gallery_github_read import _reply, _verify
    from regular_gallery_github_library import AUDIENCE, CLAIMS, OWNER_ID

    def app(env, start):
        if (enabled is not True or not _valid(reviewed_alias, ALIAS)
                or env.get("PATH_INFO") != ROUTE):
            return _reply(start, "404 Not Found", {"status": "not_found"})
        # Existing protected readonly workflow identity + repository owner only.
        if not _verify(env.get("HTTP_AUTHORIZATION"), jwks, audience=AUDIENCE,
                       required=CLAIMS | {"actor_id": OWNER_ID}, allow_github_x5t=True):
            return _reply(start, "403 Forbidden", {"status": "forbidden"})
        try:
            revision, targets = _parse_request(env, reviewed_alias)
        except Exception:
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        try:
            with gallery_deadline_scope(monotonic() + SECONDS):
                report = read_creator_inventory_scope(db_factory(), reviewed_alias,
                            expected_revision=revision, targets=targets)
            return _reply(start, "200 OK", report)
        except Exception:
            return _reply(start, "503 Service Unavailable", {"status": "unavailable"})
    return app


def make_github_creator_regular_inventory(db_factory, *, enabled=False, reviewed_alias=None):
    from regular_gallery_github_read import _FixedGithubKeys
    return _make_inventory(db_factory, _FixedGithubKeys() if enabled is True else None,
                           enabled=enabled, reviewed_alias=reviewed_alias)

# Separate source-only route. No mount, setting, or authorization expansion.
RECOVERY_ROUTE = "/api/expert/v2/gallery/library-creator-regular-recovery-asset"
RECOVERY_FLAG = "POINTIFY_RENDER_GALLERY_CREATOR_REGULAR_RECOVERY_ASSET_V1"


def read_creator_recovery_asset(db, alias, *, expected_revision, target, enabled=False, clock=monotonic):
    if enabled is not True:
        raise Unavailable()
    targets = _recovery_target(alias, expected_revision, target)
    return read_creator_inventory_scope(db, alias, expected_revision=expected_revision, targets=targets,
                                        clock=clock, _recovery=target)


def _parse_recovery_request(env, reviewed_alias):
    data = _request_body(env)
    if (type(data) is not dict or set(data) != {"schema", "creatorAlias", "expectedRevision", "target"}
            or type(data["schema"]) is not int or data["schema"] != 1 or data["creatorAlias"] != reviewed_alias):
        raise Unavailable()
    _recovery_target(reviewed_alias, data["expectedRevision"], data["target"])
    return data["expectedRevision"], data["target"]


def _make_recovery_asset(db_factory, jwks, *, enabled=False, reviewed_alias=None):
    from regular_gallery_github_read import _reply, _verify
    from regular_gallery_github_library import WRITER_AUDIENCE, WRITER_CLAIMS

    def app(env, start):
        if (enabled is not True or not _valid(reviewed_alias, ALIAS)
                or env.get("PATH_INFO") != RECOVERY_ROUTE):
            return _reply(start, "404 Not Found", {"status": "not_found"})
        # Same exact protected owner writer as the existing selected-native route.
        if not _verify(env.get("HTTP_AUTHORIZATION"), jwks, audience=WRITER_AUDIENCE,
                       required=WRITER_CLAIMS, allow_github_x5t=True):
            return _reply(start, "403 Forbidden", {"status": "forbidden"})
        try:
            revision, target = _parse_recovery_request(env, reviewed_alias)
        except Exception:
            return _reply(start, "400 Bad Request", {"status": "invalid_request"})
        try:
            with gallery_deadline_scope(monotonic() + SECONDS):
                result = read_creator_recovery_asset(db_factory(), reviewed_alias,
                                expected_revision=revision, target=target, enabled=True)
            return _reply(start, "200 OK", result)
        except Exception:
            return _reply(start, "503 Service Unavailable", {"status": "unavailable"})
    return app


def make_github_creator_regular_recovery_asset(db_factory, *, enabled=False, reviewed_alias=None):
    from regular_gallery_github_read import _FixedGithubKeys
    return _make_recovery_asset(db_factory, _FixedGithubKeys() if enabled is True else None,
                                enabled=enabled, reviewed_alias=reviewed_alias)
