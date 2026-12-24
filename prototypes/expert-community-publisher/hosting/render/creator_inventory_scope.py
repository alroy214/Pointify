"""Unmounted, read-only inventory for ONE reviewed public creator alias.

Future protected owner workflow only. Existing creator transport and source
seams; no alias enumeration, new DB permissions, title, payload, or private
identifier leaves this module. Not a complete-library discovery or write grant.
"""
from dataclasses import dataclass, field
from hashlib import sha256
from hmac import digest
import json
import re
from time import monotonic

from creator_portfolio_enrollment import ALIAS, PREFIX, resolve_creator_enrollment
from creator_portfolio_guest import _born, _opaque, _regular_rows, _scan_expert, EXPERT_FIELDS
from firebase_gallery_artifacts import _expert_png, profile_artifact
from firebase_gallery_attribution import resolve_expert_owner
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_projection import token
from firebase_library_legacy_assets import read_legacy_assets
from firebase_library_legacy_witness import (
    _capture_tx_source, read_legacy_public_regular_witness, read_public_legacy_vector,
    verify_legacy_public_guest,
)
from firestore_server import Timestamp, gallery_deadline_scope, gallery_read_deadline
from regular_firestore_contract import read_current_regular_catalog_assets

HEX = re.compile(r"[a-f0-9]{64}")
STEM = re.compile(r"cursor-[a-f0-9]{64}")
KINDS = frozenset(("native-regular", "legacy-regular", "expert"))
MAX_ROWS = 80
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
    fields: dict | None = field(default=None, repr=False)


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
    policy, = db.read(tx, ("config", "expertRecipeQueue"), mask=["enabled"], require_complete=True)
    if policy is None or policy.fields.get("enabled") is not True:
        raise Unavailable()
    owner_key = sha256(scope.uid.encode("ascii")).hexdigest()
    for ident, created, version, fields in _scan_expert(db, tx, owner_key, check):
        check()
        status = fields.get("status")
        visibility = fields.get("publicationVisibility", "visible")
        if status in ("hidden", "withdrawn", "deleted") or visibility == "hidden":
            continue
        if (status != "published" or visibility != "visible" or timestamp(created) < _born(scope)
                or timestamp(version) < timestamp(created)):
            raise Unavailable()
        date = fields.get("publishedAt")
        if ("publishedAt" in fields and (type(date) is not Timestamp or timestamp(date.value) < _born(scope)
                                        or timestamp(date.value) > timestamp(version))):
            raise Unavailable()
        published = date.value if date is not None else None
        public = _opaque(scope, "expert", ident)
        if public in candidates:
            raise Unavailable()
        # Candidate only: exact owner-job and saved-media proof is deliberately
        # deferred to the selected transaction, never inferred from ownerKey.
        candidates[public] = _Candidate("expert", public, ident, version, published, fields)
        evidence.append([public, "expert", version, published or "", created, ""])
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


def _expert(db, tx, scope, row, revision, guest_png):
    owner_key = sha256(scope.uid.encode("ascii")).hexdigest()
    if resolve_expert_owner(db, tx, row.internal_id, owner_key, require_complete=True) != scope.uid:
        raise Unavailable()
    saved, = db.read(tx, ("expertV2PublicMedia", row.internal_id),
                     mask=[*EXPERT_FIELDS, "mime", "payload", "sha256", "hotspotX", "hotspotY"], require_complete=True)
    if (saved is None or saved.version != row.version
            or {key: saved.fields[key] for key in EXPERT_FIELDS if key in saved.fields} != row.fields):
        raise Unavailable()
    png = _expert_png(saved.fields)
    profile = profile_artifact("expert", saved.fields, owner_visible=True)
    if row.published is None and (type(guest_png) is not bytes or guest_png != png):
        raise Unavailable()
    opaque = (token("expert", row.internal_id, row.published) if row.published is not None
              else sha256(("pointify-undated-expert-v1\n" + row.internal_id).encode("ascii")).hexdigest())
    png_hex, profile_hex = sha256(png).hexdigest(), sha256(profile).hexdigest()
    stem = "cursor-" + sha256((opaque + png_hex + profile_hex).encode("ascii")).hexdigest()
    return _proof(scope, row, revision, stem, png, profile, png_hex, profile_hex), png


def read_creator_inventory_scope(db, alias, *, expected_revision=None, targets=(), clock=monotonic,
                                 expert_guest_read=None):
    """One authenticated reviewed alias only; caller must enforce owner workflow gate.

    Candidate results are not exact asset evidence. Expert/legacy target proof
    uses existing canonical serializers, native receipts and independent public
    before/after witnesses; undated Expert without that existing guest reader is
    explicitly unresolved. No global coverage, caller-supplied source IDs or writes.
    """
    keys = _request(alias, expected_revision, targets)
    if getattr(db, "prefix", None) != PREFIX or (expert_guest_read is not None and not callable(expert_guest_read)):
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

    def run():
        before_legacy, before_expert = {}, {}
        if not keys or keys[0][0] != "native-regular":
            scope, candidates, revision, unresolved = db.transact(discover, read_only=True)
            if not keys:
                return {"schema": 1, "kind": "creator-candidate-scope", "creatorAlias": alias,
                        "completeWithinCreator": True, "revision": revision, "unresolvedCount": unresolved,
                        "rows": [_public_candidate(scope, row) for row in sorted(candidates.values(), key=lambda r: (r.kind, r.public_id))]}
            if revision != expected_revision:
                raise Unavailable()
            for row in _selected(candidates, keys):
                check()
                if row.kind == "legacy-regular":
                    before_legacy[row.internal_id] = read_public_legacy_vector(row.internal_id)
                elif row.published is None and expert_guest_read is not None:
                    before_expert[row.internal_id] = expert_guest_read(row.internal_id)
        def selected_read(tx):
            scope, candidates, revision, _ = _enumerate(db, tx, alias, check)
            if revision != expected_revision:
                raise Unavailable()
            proofs, post_legacy, post_expert = [], [], []
            for row in _selected(candidates, keys):
                check()
                if row.kind == "native-regular":
                    asset = read_current_regular_catalog_assets(db, tx, row.internal_id,
                              source_version=row.version, published_at=row.published)
                    proofs.append(_regular(scope, row, revision, asset))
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
                    proofs.append(_regular(scope, row, revision, asset))
                    post_legacy.append((source, witness))
                elif row.published is None and expert_guest_read is None:
                    proofs.append(dict(_public_candidate(scope, row), status="unresolved", revision=revision))
                else:
                    item, png = _expert(db, tx, scope, row, revision, before_expert.get(row.internal_id))
                    proofs.append(item)
                    if row.published is None:
                        post_expert.append((row.internal_id, png))
            return (proofs, post_legacy, post_expert), []
        proofs, post_legacy, post_expert = db.transact(selected_read, read_only=True)
        for source, prior in post_legacy:
            check()
            if verify_legacy_public_guest(source) != prior:
                raise Unavailable()
        for ident, png in post_expert:
            check()
            if expert_guest_read(ident) != png:
                raise Unavailable()
        check()
        return {"schema": 1, "kind": "creator-exact-proof-scope", "creatorAlias": alias,
                "revision": expected_revision, "rows": proofs}

    with gallery_deadline_scope(deadline):
        return run()
