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
    sources = tuple(_regular_rows(db, tx, scope, check))
    paths = []
    for ident, _, _ in sources:
        check()
        stable_key = sha256(("pointify-regular-private-slot-v1\n" + ident).encode("ascii")).hexdigest()
        paths.extend((("regularGalleryHeads", ident), ("regularGalleryStableSlots", stable_key)))
    # Keep paired head/stable probes within the existing sixteen-document
    # catalog bound as well, even when all ten native slots are occupied.
    bindings = []
    for offset in range(0, len(paths), 16):
        check()
        batch = paths[offset:offset + 16]
        found = db.read(tx, *batch, mask=["schema"], require_complete=True)
        if len(found) != len(batch):
            raise Unavailable()
        bindings.extend(found)
    if len(bindings) != len(paths):
        raise Unavailable()
    for (ident, version, published), head, stable in zip(sources, bindings[::2], bindings[1::2], strict=True):
        check()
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
                                 _recovery=None, _diagnostic_public=None):
    """One authenticated reviewed alias only; caller must enforce owner workflow gate.

    Candidate results are not exact asset evidence. Native and legacy use existing
    receipt/sidecar and independent guest brackets. Expert is deliberately outside
    this lane: no runQuery or broader access. No global completion or writes.
    """
    keys = _request(alias, expected_revision, targets)
    if _diagnostic_public is not None and (_recovery is not None or not _valid(_diagnostic_public, ALIAS)
            or not keys or any(kind != "native-regular" for kind, _ in keys)
            or ("native-regular", _diagnostic_public) not in keys):
        raise Unavailable()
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
            selected = _selected(candidates, keys)  # all requested keys must be current
            if _diagnostic_public is not None:
                selected = tuple(row for row in selected if row.public_id == _diagnostic_public)
                if len(selected) != 1:
                    raise Unavailable()
            for row in selected:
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


# Optional, one exact protected read-only diagnosis of the historical native Ring.
# Never enables the historical owner redrive, writes an outcome, or dispatches.
HISTORICAL_DIAGNOSTIC_FLAG = "POINTIFY_RENDER_GALLERY_HISTORICAL_CURRENT_DIAGNOSTIC_SOURCE"
HISTORICAL_DIAGNOSTIC_SOURCE = "88999728a8735992caa3015ee1d1711ec394d8ba"
HISTORICAL_DIAGNOSTIC_ALIAS = "ad0ba6aab6c0b3c0ce02e5294a93dab8"
HISTORICAL_DIAGNOSTIC_PUBLIC_ID = "fc6c87a5256ad7918494569979fbe6ff"
_HISTORICAL_DIAGNOSTIC_PHASES = frozenset((
    "owner-binding", "claim-current", "downstream-outcome", "native-prepare", "wire-pin",
    "actions-read-scope", "old-run", "old-run-identity", "old-run-state", "old-run-source",
    "old-run-path", "old-run-actor", "old-run-repository", "old-jobs", "old-main", "old-candidate-ref", "native-receipt", "target-main",
    "target-ref", "target-detail", "target-index", "target-creator", "target-events", "target-ledger",
    "target-assets", "native-recheck", "target-recheck", "old-terminal-recheck", "rate-budget",
    "all-preclaim-passed",
))


def _is_historical_diagnostic_request(reviewed_alias, revision, targets, approved_source):
    return (approved_source == HISTORICAL_DIAGNOSTIC_SOURCE and reviewed_alias == HISTORICAL_DIAGNOSTIC_ALIAS
            and _valid(revision, HEX) and any(target == {"type": "native-regular",
                "publicId": HISTORICAL_DIAGNOSTIC_PUBLIC_ID} for target in targets))


def _historical_diagnostic_binding(db, note):
    def read(tx):
        note("owner-binding")
        scope = resolve_creator_enrollment(db, tx, HISTORICAL_DIAGNOSTIC_ALIAS)
        ident = f"{scope.uid}_2"
        if _opaque(scope, "regular", ident) != HISTORICAL_DIAGNOSTIC_PUBLIC_ID:
            raise Unavailable()
        binding_key = sha256(("pointify-regular-private-slot-v1\n" + ident).encode("ascii")).hexdigest()
        binding, = db.read(tx, ("regularGalleryStableSlots", binding_key), require_complete=True)
        if (binding is None or binding.fields.get("designId") != ident
                or binding.fields.get("authGeneration") != scope.generation
                or not _valid(binding.fields.get("stableId"), HEX)):
            raise Unavailable()
        return binding.fields["stableId"], []
    if getattr(db, "prefix", None) != PREFIX:
        raise Unavailable()
    return db.transact(read, read_only=True)


def _historical_diagnostic_claim_read(db, stable, raw, note):
    from regular_downstream_outcome import COLLECTION, _current, _key
    key = _key(raw)
    def read(tx):
        note("claim-current")
        _current(db, tx, raw, expected_stable=stable)
        note("downstream-outcome")
        row, = db.read(tx, (COLLECTION, key), require_complete=True)
        if row is not None:
            raise Unavailable()
        return True, []
    return db.transact(read, read_only=True)


def _historical_diagnostic_reason(error):
    from urllib.error import HTTPError, URLError
    if isinstance(error, HTTPError):
        return "http-" + str(error.code) if error.code in (400, 401, 403, 404, 429, 500, 502, 503, 504) else "http-other"
    if isinstance(error, TimeoutError):
        return "deadline"
    if isinstance(error, (OSError, URLError)):
        return "network"
    if isinstance(error, (ValueError, KeyError, TypeError, Unavailable)):
        return "proof-rejected"
    return "unavailable"


def _run_historical_readonly_diagnostic(db_factory, approved_source, *, github=None, emit=print):
    from gallery_event_review_receiver import PublicGithub, prove_historical_prewrite_absence
    from regular_downstream_outcome import HISTORICAL_WIRE_SHA256
    from regular_event_runtime import _result, _READ_SECONDS
    from regular_event_v2_adapter import _decode, prepare_from_committed, receive_current
    phase = "owner-binding"
    def note(value):
        nonlocal phase
        if value not in _HISTORICAL_DIAGNOSTIC_PHASES:
            raise Unavailable()
        phase = value
    def log(message):
        emit("pointify-regular-historical-diagnostic " + message, flush=True)
    if approved_source != HISTORICAL_DIAGNOSTIC_SOURCE:
        return None
    try:
        with gallery_deadline_scope(monotonic() + _READ_SECONDS):
            stable = _historical_diagnostic_binding(db_factory(), note)
            note("native-prepare")
            candidate = prepare_from_committed(db_factory(), stable, enabled=True)
            raw = candidate.dispatch_inputs()["event"]
        note("wire-pin")
        decoded = json.loads(raw)
        if (decoded.get("creatorAlias") != HISTORICAL_DIAGNOSTIC_ALIAS or decoded.get("publicationId") != HISTORICAL_DIAGNOSTIC_PUBLIC_ID
                or not raw.isascii()):
            raise Unavailable()
        _decode(raw)
        wire_digest = sha256(raw.encode("ascii")).hexdigest()
        log("wireSha256=" + wire_digest)
        if wire_digest != HISTORICAL_WIRE_SHA256:
            raise Unavailable()
        def native(wire):
            with gallery_deadline_scope(monotonic() + _READ_SECONDS):
                return _result(receive_current(db_factory(), wire, enabled=True))
        # The normal proof returns a post-claim closure; never invoke it here.
        # No claim, mutation, dispatch, or broad reset exists in this path. The proof
        # may mint the repository-bound Actions read credential for old run/jobs;
        # the separately approved exact contents flag admits only the fixed proof GETs.
        prove_historical_prewrite_absence(raw, approved_source, native, github or PublicGithub(), note=note)
        # Same current-authority and outcome predicates as the actual claim, but
        # execute in a separate read-only transaction and perform no CAS.
        with gallery_deadline_scope(monotonic() + _READ_SECONDS):
            if _historical_diagnostic_claim_read(db_factory(), stable, raw, note) is not True:
                raise Unavailable()
        log("phase=all-preclaim-passed")
        return True
    except Exception as error:
        log("phase=" + phase + " result=" + _historical_diagnostic_reason(error))
        return False


def _is_diamond_diagnostic_request(reviewed_alias, revision, targets, source):
    from gallery_event_review_receiver import DIAMOND_DIAGNOSTIC_SOURCE
    # The existing read workflow makes discovery requests before and after. Both
    # must stay inert; only a native proof batch may contain the one fixed slot.
    return (source == DIAMOND_DIAGNOSTIC_SOURCE and reviewed_alias == HISTORICAL_DIAGNOSTIC_ALIAS
            and _valid(revision, HEX) and bool(targets)
            and all(target.get("type") == "native-regular" for target in targets))


_DIAMOND_DIAGNOSTIC_PHASES = _HISTORICAL_DIAGNOSTIC_PHASES | frozenset((
    "diamond-old-run", "diamond-old-jobs", "diamond-new-ref", "diamond-all-preclaim-passed",
))


def _diamond_diagnostic_binding(db):
    def read(tx):
        scope = resolve_creator_enrollment(db, tx, HISTORICAL_DIAGNOSTIC_ALIAS)
        ident = f"{scope.uid}_8"
        binding_key = sha256(("pointify-regular-private-slot-v1\n" + ident).encode("ascii")).hexdigest()
        binding, = db.read(tx, ("regularGalleryStableSlots", binding_key), require_complete=True)
        if (binding is None or binding.fields.get("designId") != ident
                or binding.fields.get("authGeneration") != scope.generation
                or not _valid(binding.fields.get("stableId"), HEX)):
            raise Unavailable()
        return (binding.fields["stableId"], _opaque(scope, "regular", ident)), []
    if getattr(db, "prefix", None) != PREFIX:
        raise Unavailable()
    return db.transact(read, read_only=True)


def _run_diamond_readonly_diagnostic(db_factory, approved_source, public_id, *, github=None, emit=print):
    from gallery_event_review_receiver import (DIAMOND_DIAGNOSTIC_SOURCE, PublicGithub,
                                               prove_diamond_begin_failure_absence)
    from regular_downstream_outcome import diamond_exact_wire, verify_diamond_owner_preclaim
    from regular_event_runtime import _result, _READ_SECONDS
    from regular_event_v2_adapter import prepare_from_committed, receive_current
    phase = "owner-binding"
    def note(value):
        nonlocal phase
        if value not in _DIAMOND_DIAGNOSTIC_PHASES:
            raise Unavailable()
        phase = value
        log("phase=" + phase + " result=entered")
    def log(message):
        emit("pointify-regular-diamond-diagnostic " + message, flush=True)
    if approved_source != DIAMOND_DIAGNOSTIC_SOURCE or not _valid(public_id, ALIAS):
        return None
    try:
        log("phase=owner-binding result=entered")
        with gallery_deadline_scope(monotonic() + _READ_SECONDS):
            stable, exact_public_id = _diamond_diagnostic_binding(db_factory())
            if exact_public_id != public_id:
                raise Unavailable()
            note("native-prepare")
            candidate = prepare_from_committed(db_factory(), stable, enabled=True)
            raw = candidate.dispatch_inputs()["event"]
            note("wire-pin")
            decoded = json.loads(raw)
            if (decoded.get("creatorAlias") != HISTORICAL_DIAGNOSTIC_ALIAS
                    or decoded.get("publicationId") != public_id or not diamond_exact_wire(raw)):
                raise Unavailable()
            note("claim-current")
            if verify_diamond_owner_preclaim(db_factory(), stable, raw) is not True:
                raise Unavailable()
        def native(wire):
            with gallery_deadline_scope(monotonic() + _READ_SECONDS):
                return _result(receive_current(db_factory(), wire, enabled=True))
        # Only GET proof. Never invoke the returned post-claim closure; this route
        # has no writer factory, CAS, sender, or caller-selected target.
        prove_diamond_begin_failure_absence(raw, approved_source, native,
                                             github or PublicGithub(), note=note, diagnostic=True)
        with gallery_deadline_scope(monotonic() + _READ_SECONDS):
            note("claim-current")
            if verify_diamond_owner_preclaim(db_factory(), stable, raw) is not True:
                raise Unavailable()
        log("phase=all-preclaim-passed")
        return True
    except Exception as error:
        log("phase=" + phase + " result=" + _historical_diagnostic_reason(error))
        return False


def _make_inventory(db_factory, jwks, *, enabled=False, reviewed_alias=None, diagnostic_source=None,
                    diamond_source=None):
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
        requested = _is_historical_diagnostic_request(reviewed_alias, revision, targets, diagnostic_source)
        if _is_diamond_diagnostic_request(reviewed_alias, revision, targets, diamond_source):
            # The normal response still requires every asset. Diagnose the exact
            # selected current Diamond before unrelated assets consume that deadline.
            phase = "target-binding"
            def diagnostic_log(message):
                print("pointify-regular-diamond-diagnostic " + message, flush=True)
            diagnostic_log("phase=target-binding result=entered")
            try:
                with gallery_deadline_scope(monotonic() + SECONDS):
                    _, exact_public = _diamond_diagnostic_binding(db_factory())
                    if sum(target == {"type":"native-regular", "publicId":exact_public} for target in targets) != 1:
                        raise Unavailable()
                    phase = "inventory-target-proof"
                    diagnostic_log("phase=inventory-target-proof result=entered")
                    target_report = read_creator_inventory_scope(db_factory(), reviewed_alias,
                            expected_revision=revision, targets=targets, _diagnostic_public=exact_public)
                # Private partial proof is never returned to the caller. The
                # original full request still has a fresh ordinary snapshot below.
                rows = target_report.get("rows", [])
                if (target_report.get("kind") != "creator-regular-exact-proof-scope"
                        or target_report.get("creatorAlias") != reviewed_alias
                        or target_report.get("revision") != revision
                        or type(rows) is not list or len(rows) != 1 or type(rows[0]) is not dict
                        or rows[0].get("type") != "native-regular" or rows[0].get("publicId") != exact_public
                        or rows[0].get("creatorAlias") != reviewed_alias or rows[0].get("revision") != revision
                        or rows[0].get("status") != "verified"
                        or not _valid(rows[0].get("pngSha256"), HEX) or not _valid(rows[0].get("profileSha256"), HEX)):
                    raise Unavailable()
                diagnostic_log("phase=inventory-target-proof result=verified")
                _run_diamond_readonly_diagnostic(db_factory, diamond_source, exact_public)
            except Exception as error:
                diagnostic_log("phase=" + phase + " result=" + _historical_diagnostic_reason(error))
        try:
            with gallery_deadline_scope(monotonic() + SECONDS):
                report = read_creator_inventory_scope(db_factory(), reviewed_alias,
                            expected_revision=revision, targets=targets)
        except Exception as error:
            if requested:
                print("pointify-regular-historical-diagnostic phase=inventory-target-proof result="
                      + _historical_diagnostic_reason(error), flush=True)
            return _reply(start, "503 Service Unavailable", {"status": "unavailable"})
        if requested:
            if any(row.get("type") == "native-regular" and row.get("publicId") == HISTORICAL_DIAGNOSTIC_PUBLIC_ID
                   and row.get("status") == "verified" for row in report.get("rows", [])):
                _run_historical_readonly_diagnostic(db_factory, diagnostic_source)
            else:
                print("pointify-regular-historical-diagnostic phase=inventory-target-proof result=not-verified", flush=True)
        return _reply(start, "200 OK", report)
    return app


def make_github_creator_regular_inventory(db_factory, *, enabled=False, reviewed_alias=None):
    from os import environ
    from regular_gallery_github_read import _FixedGithubKeys
    from gallery_event_review_receiver import DIAMOND_DIAGNOSTIC_FLAG, DIAMOND_REDRIVE_SOURCE
    return _make_inventory(db_factory, _FixedGithubKeys() if enabled is True else None,
                           enabled=enabled, reviewed_alias=reviewed_alias,
                           diagnostic_source=environ.get(HISTORICAL_DIAGNOSTIC_FLAG),
                           diamond_source=(environ.get(DIAMOND_DIAGNOSTIC_FLAG)
                                           if not environ.get(DIAMOND_REDRIVE_SOURCE) else None))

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
