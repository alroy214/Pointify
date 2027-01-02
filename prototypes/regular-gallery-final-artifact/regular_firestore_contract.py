"""Non-activated Regular canonical Firestore schema and write preparation.

Private candidate: regularGalleryHeads/{owner-slot} +
regularGalleryOperations/{app-nonce}, exactly as the reviewed Android write.
Private finalized v1: regularGalleryFinalOperations/{server-op},
regularGalleryCurrent/{publication-key}, regularGalleryCanonicalPng/{server-op}.
The Render first-finalization caller also creates a private source-slot binding.
No public reader, retirement, or replacement of a bound slot is implemented here.
Only the eventual authorized caller may commit prepared writes in the same
transaction as the final read. Nothing here authenticates a request, opens a
transaction, performs a commit, or adapts Expert operations.
"""
from dataclasses import dataclass
from datetime import datetime, timezone
from hashlib import sha256
import json
import re

import time

from firebase_gallery_vector import Unavailable, vector_profile
from firestore_server import Timestamp, native_erasure_operation_path
from regular_commit_prepare import Candidate, ReadEvidence, TrustedRegularWork, prepare_first_create, render_candidate
from regular_final_contract import Versioned, _hex, _version, verify_original_regular_png

PREFIX = "projects/pointify-community-preview/databases/(default)/documents"
DESIGN = re.compile(r"^([A-Za-z0-9_-]{1,128})_(10|[1-9])$")
UID = re.compile(r"^[A-Za-z0-9_-]{1,128}$")


@dataclass(frozen=True)
class RegularLinks:
    work: TrustedRegularWork
    final: tuple
    pointer: tuple
    png: tuple


@dataclass(frozen=True)
class VerifiedRegularOwner:
    """Construct server-side from a verified, unexpired Preview Firebase identity only."""
    uid: str
    auth_time_seconds: int
    email_verified: bool


@dataclass(frozen=True)
class _Observed:
    links: RegularLinks
    evidence: ReadEvidence
    gate_versions: tuple


@dataclass(frozen=True)
class RegularPreparedRender:
    candidate: Candidate
    gate_versions: tuple


def _opaque(domain, *values):
    return sha256("\n".join((domain, *values)).encode("ascii")).hexdigest()


def resolve_regular_links(design, generation, candidate_nonce, source_version):
    """Derive private lookup paths. Inputs already require separate authority proof."""
    if (type(design) is not str or DESIGN.fullmatch(design) is None
            or type(generation) is not int or not 0 < generation < 10**15
            or not _hex(candidate_nonce) or not _version(source_version)):
        raise Unavailable()
    incarnation = _opaque("pointify-regular-incarnation-v1", design, str(generation), candidate_nonce)
    public_key = _opaque("pointify-regular-publication-key-v1", incarnation)
    operation = _opaque("pointify-regular-server-operation-v1", incarnation, source_version)
    return RegularLinks(
        TrustedRegularWork(operation, public_key, incarnation, generation),
        ("regularGalleryFinalOperations", operation),
        ("regularGalleryCurrent", public_key),
        ("regularGalleryCanonicalPng", operation),
    )


def _row(doc):
    return None if doc is None else Versioned(doc.fields, doc.version)


def _observe(db, txn, actor, *, slot, candidate_nonce, enabled):
    if (enabled is not True or getattr(db, "prefix", None) != PREFIX
            or type(txn) is not str or not txn or type(actor) is not VerifiedRegularOwner
            or actor.email_verified is not True or type(actor.uid) is not str or not UID.fullmatch(actor.uid)
            or type(actor.auth_time_seconds) is not int or actor.auth_time_seconds <= 0
            or type(slot) is not int or not 1 <= slot <= 10 or not _hex(candidate_nonce)):
        raise Unavailable()
    uid, design = actor.uid, f"{actor.uid}_{slot}"
    parent, erasure = native_erasure_operation_path(uid)
    owner_key = sha256(uid.encode("ascii")).hexdigest()
    head, receipt, source, generation, config, *gates = db.read(
        txn, ("regularGalleryHeads", design), ("regularGalleryOperations", candidate_nonce),
        ("designs", design), ("communityAccountErasureAccountGenerations", uid), ("config", "community"),
        (parent, erasure), (parent, erasure.upper()),
        ("communityAccountErasureOwnerFences", erasure), ("communityAccountErasureOwnerFences", erasure.upper()),
        ("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid),
        ("communityAccountVisibility", owner_key), require_complete=True,
    )
    if any(doc is None for doc in (head, receipt, source, generation, config)):
        raise Unavailable()
    if any(doc is not None for doc in gates[:4]):
        raise Unavailable()
    if any(doc is not None and doc.fields.get("state") != "visible" for doc in gates[4:]):
        raise Unavailable()
    if any(config.fields.get(key) is not True for key in ("enabled", "publicReadEnabled", "writesEnabled")):
        raise Unavailable()
    birth = generation.fields.get("createdAtMs")
    if type(birth) is not int or not 0 < birth <= actor.auth_time_seconds * 1000:
        raise Unavailable()
    stamp = head.fields.get("committedAt")
    head_shape = {"schema": 1, "operationId": candidate_nonce, "committedAt": stamp}
    data = source.fields
    if (type(stamp) is not Timestamp or type(head.fields.get("schema")) is not int
            or type(receipt.fields.get("schema")) is not int
            or head.fields != head_shape
            or receipt.fields != head_shape | {"designId": design, "action": "publish"}
            or not head.version == receipt.version == source.version
            or data.get("ownerUid") != uid or data.get("slot") != str(slot) or data.get("status") != "published"
            or data.get("updatedAt") != stamp or data.get("publishedAt") != stamp):
        raise Unavailable()
    links = resolve_regular_links(design, birth, candidate_nonce, source.version)
    final, pointer, png = db.read(txn, links.final, links.pointer, links.png, require_complete=True)
    gate_versions = tuple(None if doc is None else doc.version for doc in (generation, config, *gates))
    if any(v is not None and not _version(v) for v in gate_versions):
        raise Unavailable()
    return _Observed(links, ReadEvidence(links.work, _row(source), True, True,
                                         _row(final), _row(pointer), _row(png)), gate_versions)


def observe_regular_first_publication(db, txn, actor, *, slot, candidate_nonce, enabled=False):
    """Read one snapshot; caller must not expose the private candidate or diagnostics."""
    return _observe(db, txn, actor, slot=slot, candidate_nonce=candidate_nonce, enabled=enabled)


def inspect_regular_finalize_receipt(db, txn, actor, *, slot, candidate_nonce, enabled=False):
    """Resolve one authenticated first-publish receipt without rendering or writing.

    Only a genuinely new canonical group can render. A partial/legacy group is not
    completed or backfilled here. Replays verify the exact stored originals and
    return only the private stable selector to the existing delivery mechanism.
    """
    current = _observe(db, txn, actor, slot=slot, candidate_nonce=candidate_nonce, enabled=enabled)
    design = f"{actor.uid}_{slot}"
    key = _opaque("pointify-regular-private-slot-v1", design)
    binding, profile = db.read(
        txn, ("regularGalleryStableSlots", key),
        ("regularGalleryCanonicalProfile", current.links.work.operation), require_complete=True,
    )
    originals = (current.evidence.final, current.evidence.pointer, current.evidence.sidecar)
    if binding is None:
        if profile is not None or any(row is not None for row in originals):
            raise Unavailable()
        return current, None
    stable = binding.fields.get("stableId")
    if profile is None or any(row is None for row in originals) or not _hex(stable):
        raise Unavailable()
    checked, _, source_version = _observe_regular_stable(
        db, txn, stable, with_assets=True, expected_binding_key=key,
    )
    if (checked["visibility"] != "current"
            or _canonical_instant(source_version) != _canonical_instant(current.evidence.source.version)
            or binding.fields.get("operationId") != current.links.work.operation):
        raise Unavailable()
    return current, stable


def render_observed_regular(observed, *, render_png, enabled=False):
    """Outside transactions only; use the reviewed normalized PNG adapter."""
    if type(observed) is not _Observed or enabled is not True:
        raise Unavailable()
    candidate = render_candidate(observed.evidence, render_png=render_png, enabled=True)
    return RegularPreparedRender(candidate, observed.gate_versions)


MAX_REGULAR_PROFILE_BYTES = 2048


def _canonical_regular_profile(record):
    profile = vector_profile(record, owner_visible=True)
    canonical = json.dumps(json.loads(profile), sort_keys=True, separators=(",", ":"), allow_nan=False).encode("utf-8")
    if not 1 <= len(canonical) <= MAX_REGULAR_PROFILE_BYTES:
        raise Unavailable()
    return canonical


def _profile_sidecar(work, profile):
    return {"schema": 1, "operationId": work.operation, "mime": "application/json",
            "profile": profile, "profileSha256": sha256(profile).hexdigest()}


def _stored_profile(doc, version, expected):
    if (doc is None or doc.version != version or type(doc.fields.get("schema")) is not int
            or type(doc.fields.get("profile")) is not bytes or doc.fields != expected):
        raise Unavailable()
    return doc.fields["profile"]


def prepare_regular_first_writes(
    db, txn, actor, prepared, *, slot, candidate_nonce, stable_slot_candidate, enabled=False, gallery_delivery=False,
    creator_enrollment=False,
):
    """Atomic first create, including private slot binding; never returns a public receipt."""
    if (type(prepared) is not RegularPreparedRender or enabled is not True
            or not _hex(stable_slot_candidate)):
        raise Unavailable()
    current = _observe(db, txn, actor, slot=slot, candidate_nonce=candidate_nonce, enabled=True)
    if current.gate_versions != prepared.gate_versions:
        raise Unavailable()
    plan = prepare_first_create(prepared.candidate, current.evidence, enabled=True)
    # This deterministic locator is strictly private; it is not the random stable ID.
    design = f"{actor.uid}_{slot}"
    path = ("regularGalleryStableSlots", _opaque("pointify-regular-private-slot-v1", design))
    (binding,) = db.read(txn, path, require_complete=True)
    work = current.links.work
    # A reused account must never claim a leftover first-publish aggregate from an earlier era.
    try:
        committed = datetime.fromisoformat(current.evidence.source.version)
    except ValueError:
        raise Unavailable() from None
    epoch_offset = committed - datetime(1970, 1, 1, tzinfo=timezone.utc)
    committed_ms = (epoch_offset.days * 86400 + epoch_offset.seconds) * 1000 + epoch_offset.microseconds // 1000
    if committed_ms < work.auth_generation:
        raise Unavailable()
    expected = {
        "schema": 1,
        "designId": design,
        "authGeneration": work.auth_generation,
        "incarnation": work.incarnation,
        "operationId": work.operation,
        "sourceVersion": current.evidence.source.version,
        "pngSha256": prepared.candidate.png_digest,
    }
    profile = _canonical_regular_profile(current.evidence.source.fields)
    profile_path = ("regularGalleryCanonicalProfile", work.operation)
    (saved_profile,) = db.read(txn, profile_path, require_complete=True)
    profile_sidecar = _profile_sidecar(work, profile)
    if profile_sidecar["profileSha256"] != prepared.candidate.vector_digest:
        raise Unavailable()
    if binding is not None:
        stable_id = binding.fields.get("stableId")
        if (plan is not None or not _hex(stable_id) or type(binding.fields.get("schema")) is not int
                or type(binding.fields.get("authGeneration")) is not int
                or binding.fields != expected | {"stableId": stable_id}
                or binding.version != current.evidence.final.version):
            raise Unavailable()
        reverse_path = ("regularGalleryStableReverse", stable_id)
        (reverse,) = db.read(txn, reverse_path, require_complete=True)
        if (reverse is None or reverse.version != binding.version or type(reverse.fields.get("schema")) is not int
                or reverse.fields != {"schema": 1, "bindingKey": path[1]}):
            raise Unavailable()
        # Compatible legacy retry: never backfill a profile or claim stored bytes when none exists.
        if saved_profile is not None:
            _stored_profile(saved_profile, binding.version, profile_sidecar)
        return []
    if plan is None or saved_profile is not None:
        # Older finalized groups without the original atomic binding are not silently backfilled.
        raise Unavailable()
    reverse_path = ("regularGalleryStableReverse", stable_slot_candidate)
    (reverse,) = db.read(txn, reverse_path, require_complete=True)
    if reverse is not None:
        raise Unavailable()
    writes = [db.write(target, data, exists=False) for target, data in (
        (current.links.final, plan.final),
        (current.links.pointer, plan.pointer),
        (current.links.png, plan.sidecar),
        (path, expected | {"stableId": stable_slot_candidate}),
        (reverse_path, {"schema": 1, "bindingKey": path[1]}),
        (profile_path, profile_sidecar),
    )]
    if gallery_delivery is True:
        writes += _pending_regular_delivery(
            db, txn, stable_slot_candidate, current.evidence.source.version, "current", require_new=True,
        )
    if creator_enrollment is True:
        from creator_portfolio_enrollment import capture_creator_enrollment
        _, creator_writes = capture_creator_enrollment(
            db, txn, uid=actor.uid, expected_generation=work.auth_generation,
            verified_publication_origin=current.evidence.source.fields.get("createdAt"),
        )
        writes += creator_writes
    return writes


INCARNATION_HINT = re.compile(r"([1-9][0-9]{0,10}):(0|[1-9][0-9]{0,8})")


def _canonical_instant(value):
    if not _version(value):
        raise Unavailable()
    base, fraction = (value[:-1].split(".", 1) + [""])[:2]
    try:
        seconds = datetime.fromisoformat(base).replace(tzinfo=timezone.utc)
    except ValueError:
        raise Unavailable() from None
    delta = seconds - datetime(1970, 1, 1, tzinfo=timezone.utc)
    return delta.days * 86400 + delta.seconds, int(fraction.ljust(9, "0"))


PUBLIC_CREATOR_ALIAS = re.compile(r"[a-f0-9]{32}")
PUBLIC_CREATOR_HANDLE = re.compile(
    r"(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|velvet)"
    r"_(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}"
)


def _reviewed_creator_alias(db, txn, alias, *, uid, birth, config, vector, owner):
    """A reviewed private hint is only a selector; use the established creator-binding shape."""
    if (type(alias) is not str or PUBLIC_CREATOR_ALIAS.fullmatch(alias) is None
            or config.get("publicCreatorSplitEnabled") is not True):
        return None
    binding, public, profile = db.read(
        txn, ("publicCreatorIndexBindings", alias), ("publicCreatorProfiles", alias),
        ("profiles", uid), require_complete=True,
    )
    if any(row is None for row in (binding, public, profile)):
        return None
    fields = binding.fields
    items = fields.get("items")
    handle = profile.fields.get("handle")
    if (set(fields) != {"schema", "uid", "generation", "vectorMarker", "ownerMarker", "items"}
            or type(fields.get("schema")) is not int or fields["schema"] != 1 or fields["uid"] != uid
            or type(fields["generation"]) is not int or fields["generation"] != birth
            or fields["vectorMarker"] is not (vector is not None) or fields["ownerMarker"] is not (owner is not None)
            or any(row is not None and row.fields.get("state") != "visible" for row in (vector, owner))
            or type(items) is not list or not 1 <= len(items) <= 2
            or any(type(item) is not str or PUBLIC_CREATOR_ALIAS.fullmatch(item) is None for item in items)
            or len(set(items)) != len(items)
            or type(handle) is not str or PUBLIC_CREATOR_HANDLE.fullmatch(handle) is None
            or profile.fields.get("displayName") != handle
            or public.fields != {"alias": alias, "name": "@" + handle, "items": items}):
        return None
    return alias


def _public_descriptor(stable_id, published_at):
    seconds, nanos = _canonical_instant(published_at)
    date = datetime.fromtimestamp(seconds, tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%S")
    return {
        "kind": "vector",
        "stem": "cursor-" + _opaque("pointify-regular-descriptor-stem-v1", stable_id),
        # This is the existing Regular caption whitelist default. Do not adopt user text or legacy curated names.
        "caption": "Vector",
        "publishedAt": f"{date}.{nanos:09d}Z",
    }


def _observe_regular_visibility(
    db, txn, uid, slot, *, hint=None, actor_auth_ms=None, binding_version=None,
    with_assets=False, with_descriptor=False, creator_alias_hint=None, checkpoint=None,
    require_catalog_reverse=False, catalog_source=None,
):
    if checkpoint is None:
        checkpoint = lambda _: None
    checkpoint("source-authority")
    design = f"{uid}_{slot}"
    parent, erase = native_erasure_operation_path(uid)
    owner_key = sha256(uid.encode("ascii")).hexdigest()
    binding_path = ("regularGalleryStableSlots", _opaque("pointify-regular-private-slot-v1", design))
    head, source, generation, config, binding, *gates = db.read(
        txn, ("regularGalleryHeads", design), ("designs", design),
        ("communityAccountErasureAccountGenerations", uid), ("config", "community"), binding_path,
        (parent, erase), (parent, erase.upper()),
        ("communityAccountErasureOwnerFences", erase), ("communityAccountErasureOwnerFences", erase.upper()),
        ("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid),
        ("communityAccountVisibility", owner_key), require_complete=True,
    )
    if (any(row is None for row in (head, source, generation, config, binding))
            or any(row is not None for row in gates[:4])
            or any(row is not None and row.fields.get("state") != "visible" for row in gates[4:])
            or any(config.fields.get(key) is not True for key in ("enabled", "publicReadEnabled", "writesEnabled"))):
        raise Unavailable()
    if catalog_source is not None:
        # Exact same-transaction projection replaces only the former masked native catalog read.
        version, expected = catalog_source
        mask = ("status", "ownerUid", "publishedAt", "hasImage", "version", "pointer", "title")
        actual = {key: source.fields[key] for key in mask if key in source.fields}
        if source.version != version or type(expected) is not dict or actual != expected:
            raise Unavailable()
    checkpoint("source-clock")
    birth = generation.fields.get("createdAtMs")
    nonce, published = head.fields.get("operationId"), head.fields.get("committedAt")
    created, changed = (source.fields.get(key) for key in ("createdAt", "updatedAt"))
    if (type(birth) is not int or not 0 < birth < 10**15
            or (actor_auth_ms is not None and birth > actor_auth_ms)
            or type(published) is not Timestamp or type(created) is not Timestamp or type(changed) is not Timestamp
            or not _hex(nonce) or type(head.fields.get("schema")) is not int
            or head.fields != {"schema": 1, "operationId": nonce, "committedAt": published}):
        raise Unavailable()
    published_instant = _canonical_instant(published.value)
    changed_instant = _canonical_instant(changed.value)
    created_instant = _canonical_instant(created.value)
    head_instant = _canonical_instant(head.version)
    source_instant = _canonical_instant(source.version)
    # The original native publish binds all three field timestamps to Rules request.time.
    # Firestore REQUEST_TIME has millisecond precision; metadata updateTime is independent.
    # Reuse the exact first-publish fence only while the source is still that original
    # atomic revision. The original receipt, binding and artifact proofs below remain
    # mandatory. Every later mutation still requires the previous strict clock checks.
    original_revision = (
        head.version == source.version and changed == published
        and source.fields.get("status") == "published"
        and "ownerManualHide" not in source.fields
    )
    if ((not original_revision
         and (published_instant != head_instant or changed_instant != source_instant))
            or (original_revision and created_instant > published_instant)
            or (hint is not None and created_instant != hint)
            or created_instant > head_instant or head_instant > source_instant):
        raise Unavailable()
    secs, nanos = head_instant
    if secs * 1000 + nanos // 1_000_000 < birth:
        raise Unavailable()
    checkpoint("source-identity")
    data = source.fields
    if (data.get("ownerUid") != uid or data.get("slot") != str(slot)
            or type(data.get("version")) is not int or data["version"] != 1 or data.get("hasImage") is not False
            or data.get("publishedAt") != published):
        raise Unavailable()
    checkpoint("original-binding")
    links = resolve_regular_links(design, birth, nonce, head.version)
    work, fields = links.work, binding.fields
    stable, png_hash = fields.get("stableId"), fields.get("pngSha256")
    if (not _hex(stable) or not _hex(png_hash) or type(fields.get("schema")) is not int
            or type(fields.get("authGeneration")) is not int or not _version(binding.version)
            or (binding_version is not None and binding.version != binding_version)
            or fields != {"schema": 1, "designId": design, "authGeneration": birth, "incarnation": work.incarnation,
                          "operationId": work.operation, "sourceVersion": head.version, "pngSha256": png_hash,
                          "stableId": stable}):
        raise Unavailable()
    if getattr(db, "creator_guest_dependencies", None) is not None:
        from creator_guest_transport_scope import guest_dependencies
        guest = guest_dependencies(db, txn)
        if (not require_catalog_reverse or actor_auth_ms is not None or data.get("status") != "published"
                or "ownerManualHide" in data):
            raise Unavailable()
        specs = guest.claim_regular(uid, birth, design, source.version, data["publishedAt"].value,
                                    nonce, head.version, published, stable, binding.version)
        guest.confirm_regular(design, db.read_creator_guest_witnesses(txn, specs))
    if require_catalog_reverse:
        # The full authority read already includes the exact stable binding.
        # Attest its reverse in the same transaction before reading any receipt/assets.
        reverse, = db.read(txn, ("regularGalleryStableReverse", stable), require_complete=True)
        if (reverse is None or not _version(reverse.version) or type(reverse.fields.get("schema")) is not int
                or reverse.fields != {"schema": 1, "bindingKey": binding_path[1]}
                or binding.version != reverse.version):
            raise Unavailable()
    checkpoint("original-receipt")
    (receipt,) = db.read(txn, ("regularGalleryOperations", nonce), require_complete=True)
    if (receipt is None or receipt.version != head.version or type(receipt.fields.get("schema")) is not int
            or receipt.fields != head.fields | {"action": "publish", "designId": design}):
        raise Unavailable()

    checkpoint("visibility-state")
    proof = data.get("ownerManualHide")
    sanitized = {"stableId": stable}
    assets = {}
    if data.get("status") == "hidden":
        if (type(proof) is not dict or set(proof) != {"prior", "generationMs", "incarnation", "hiddenAt"}
                or proof["prior"] != "published" or proof["incarnation"] != created or proof["hiddenAt"] != changed
                or (proof["generationMs"] is not None
                    and (type(proof["generationMs"]) is not int or proof["generationMs"] != birth))):
            raise Unavailable()
        sanitized["visibility"] = "retired"
    elif data.get("status") == "published" and "ownerManualHide" not in data:
        checkpoint("original-artifact")
        final, pointer, png = db.read(txn, links.final, links.pointer, links.png, require_complete=True)
        if (final is None or final.version != binding.version or final.fields.get("pngSha256") != png_hash):
            raise Unavailable()
        from regular_content_replacement import current_replacement
        checkpoint("canonical-profile")
        profile = _canonical_regular_profile(data)
        checkpoint("replacement-revision")
        replacement = current_replacement(db, txn, stable, work, source.version, profile)
        checkpoint("original-profile")
        original_profile = profile
        original_proof = None
        if replacement is not None or with_assets:
            original_proof, = db.read(txn, ("regularGalleryCanonicalProfile", work.operation), require_complete=True)
        if replacement is not None:
            if original_proof is None or type(original_proof.fields.get("profile")) is not bytes:
                raise Unavailable()
            original_profile = original_proof.fields["profile"]
            _stored_profile(original_proof, binding.version, _profile_sidecar(work, original_profile))
        checkpoint("original-png")
        png_bytes = verify_original_regular_png(
            _row(final), _row(pointer), _row(png),
            operation=work.operation, publication_key=work.publication_key, incarnation=work.incarnation,
            generation=birth, original_version=head.version, current_profile=original_profile,
        )
        checkpoint("current-profile")
        sidecar = _profile_sidecar(work, profile)
        current_png = png_hash if replacement is None else replacement["pngSha256"]
        sanitized.update(visibility="current", pngSha256=current_png, profileSha256=sidecar["profileSha256"])
        if with_assets:
            if replacement is None:
                assets = {"png": png_bytes, "profile": _stored_profile(original_proof, binding.version, sidecar)}
            else:
                assets = {"png": replacement["png"], "profile": profile}
        if with_descriptor:
            descriptor = _public_descriptor(stable, published.value)
            alias = _reviewed_creator_alias(
                db, txn, creator_alias_hint, uid=uid, birth=birth, config=config.fields,
                vector=gates[4], owner=gates[5],
            )
            if alias is not None:
                descriptor["creatorAlias"] = alias
            assets["descriptor"] = descriptor
    else:
        raise Unavailable()
    return sanitized, assets, source.version


def _regular_owner_visibility(db, txn, actor, *, slot, incarnation_hint, enabled, checkpoint=None):
    """Owner wake reconciles current authority, never an exact client event. No public output."""
    if (enabled is not True or getattr(db, "prefix", None) != PREFIX
            or type(txn) is not str or not txn or type(actor) is not VerifiedRegularOwner
            or actor.email_verified is not True or type(actor.uid) is not str or not UID.fullmatch(actor.uid)
            or type(actor.auth_time_seconds) is not int or not 0 < actor.auth_time_seconds <= int(time.time())
            or type(slot) is not int or not 1 <= slot <= 10 or type(incarnation_hint) is not str):
        raise Unavailable()
    hint = INCARNATION_HINT.fullmatch(incarnation_hint)
    if hint is None:
        raise Unavailable()
    return _observe_regular_visibility(
        db, txn, actor.uid, slot, hint=tuple(map(int, hint.groups())),
        actor_auth_ms=actor.auth_time_seconds * 1000, checkpoint=checkpoint,
    )


def _observe_regular_gate_retirement(
    db, txn, uid, slot, *, hint=None, actor_auth_ms=None, binding_version=None,
):
    """Strict retirement-only observation when a revocation gate blocks _observe_regular_visibility.

    NEVER returns 'current' or assets. Requires exact owner/slot/binding/reverse/generation
    identity AND proof that at least one revocation gate (erasure op/fence, account visibility
    hide, global config disable, or hidden/erased source) is actually tripped.
    """
    if (getattr(db, "prefix", None) != PREFIX or type(txn) is not str or not txn
            or type(uid) is not str or not UID.fullmatch(uid)
            or type(slot) is not int or not 1 <= slot <= 10):
        raise Unavailable()
    design = f"{uid}_{slot}"
    parent, erase = native_erasure_operation_path(uid)
    owner_key = sha256(uid.encode("ascii")).hexdigest()
    binding_key = _opaque("pointify-regular-private-slot-v1", design)
    binding_path = ("regularGalleryStableSlots", binding_key)
    head, source, generation, config, binding, *gates = db.read(
        txn, ("regularGalleryHeads", design), ("designs", design),
        ("communityAccountErasureAccountGenerations", uid), ("config", "community"), binding_path,
        (parent, erase), (parent, erase.upper()),
        ("communityAccountErasureOwnerFences", erase), ("communityAccountErasureOwnerFences", erase.upper()),
        ("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid),
        ("communityAccountVisibility", owner_key), require_complete=True,
    )
    if binding is None or generation is None or not _version(binding.version):
        raise Unavailable()
    if binding_version is not None and binding.version != binding_version:
        raise Unavailable()
    fields = binding.fields
    stable = fields.get("stableId")
    birth = generation.fields.get("createdAtMs")
    if (not _hex(stable) or type(fields.get("schema")) is not int or fields.get("schema") != 1
            or fields.get("designId") != design
            or type(birth) is not int or not 0 < birth < 10**15
            or (actor_auth_ms is not None and birth > actor_auth_ms)
            or type(fields.get("authGeneration")) is not int or fields.get("authGeneration") != birth
            or not _version(fields.get("sourceVersion"))):
        raise Unavailable()
    (reverse,) = db.read(txn, ("regularGalleryStableReverse", stable), require_complete=True)
    if (reverse is None or reverse.version != binding.version
            or type(reverse.fields.get("schema")) is not int
            or reverse.fields != {"schema": 1, "bindingKey": binding_key}):
        raise Unavailable()
    erasure_tripped = any(row is not None for row in gates[:4])
    visibility_tripped = any(row is not None and row.fields.get("state") != "visible" for row in gates[4:])
    config_tripped = (
        config is None
        or any(config.fields.get(k) is not True for k in ("enabled", "publicReadEnabled", "writesEnabled"))
    )
    if source is not None:
        sdata = source.fields
        if sdata.get("ownerUid") != uid or sdata.get("slot") != str(slot):
            raise Unavailable()
        created = sdata.get("createdAt")
        if hint is not None:
            if type(created) is not Timestamp or _canonical_instant(created.value) != hint:
                raise Unavailable()
        source_revoked = (
            sdata.get("status") in ("hidden", "account_hidden")
            or "ownerManualHide" in sdata
            or "accountVisibilityHold" in sdata
        )
    else:
        # Missing source doc is only an authorized retirement under active erasure.
        if not erasure_tripped:
            raise Unavailable()
        source_revoked = True
    if not (erasure_tripped or visibility_tripped or config_tripped or source_revoked):
        raise Unavailable()
    versions = [binding.fields["sourceVersion"], binding.version]
    for doc in (source, config, head, *gates):
        if doc is not None and _version(doc.version):
            versions.append(doc.version)
    effective_version = max(versions, key=_canonical_instant)
    return {"stableId": stable, "visibility": "retired"}, {}, effective_version


def _regular_owner_retirement_or_visibility(db, txn, actor, *, slot, incarnation_hint, enabled):
    """Owner reconcile path: preserves exact _regular_owner_visibility, falling back strictly to
    authorized retirement when an erasure/visibility/config revocation gate is active."""
    try:
        return _regular_owner_visibility(
            db, txn, actor, slot=slot, incarnation_hint=incarnation_hint, enabled=enabled,
        )
    except Unavailable:
        pass
    if (enabled is not True or getattr(db, "prefix", None) != PREFIX
            or type(txn) is not str or not txn or type(actor) is not VerifiedRegularOwner
            or actor.email_verified is not True or type(actor.uid) is not str or not UID.fullmatch(actor.uid)
            or type(actor.auth_time_seconds) is not int or not 0 < actor.auth_time_seconds <= int(time.time())
            or type(slot) is not int or not 1 <= slot <= 10 or type(incarnation_hint) is not str):
        raise Unavailable()
    hint = INCARNATION_HINT.fullmatch(incarnation_hint)
    if hint is None:
        raise Unavailable()
    return _observe_regular_gate_retirement(
        db, txn, actor.uid, slot, hint=tuple(map(int, hint.groups())),
        actor_auth_ms=actor.auth_time_seconds * 1000,
    )


def prepare_regular_reconcile(db, txn, actor, *, slot, incarnation_hint, enabled=False):
    sanitized, _, _ = _regular_owner_visibility(
        db, txn, actor, slot=slot, incarnation_hint=incarnation_hint, enabled=enabled,
    )
    return _regular_visibility_writes(db, txn, sanitized)


def prepare_regular_reconcile_delivery(db, txn, actor, *, slot, incarnation_hint, enabled=False):
    """Authorizes the owner and atomically coalesces their latest revision for delivery."""
    phase = "owner-admission"

    def checkpoint(current):
        nonlocal phase
        phase = current

    try:
        sanitized, _, source_version = _regular_owner_visibility(
            db, txn, actor, slot=slot, incarnation_hint=incarnation_hint, enabled=enabled,
            checkpoint=checkpoint,
        )
        stable = sanitized["stableId"]
        checkpoint("private-visibility")
        writes = _regular_visibility_writes(db, txn, sanitized)
        checkpoint("durable-revision")
        writes += _pending_regular_delivery(db, txn, stable, source_version, sanitized["visibility"])
        return stable, writes
    except Unavailable:
        _log_regular_reconcile_phase(phase)
        raise


def _log_regular_reconcile_phase(phase):
    # Fixed private operational stages only; never include IDs, timestamps, rows or exceptions.
    if phase not in (
        "owner-admission", "source-authority", "source-clock", "source-identity",
        "original-binding", "original-receipt", "visibility-state", "original-artifact",
        "canonical-profile", "replacement-revision", "original-profile", "original-png",
        "current-profile", "private-visibility", "durable-revision",
    ):
        return
    print("pointify-regular-reconcile phase=" + phase, flush=True)


def _regular_visibility_writes(db, txn, sanitized):
    # Private until an independently reviewed consumer is enabled. Reconciliation never returns these fields.
    stable = sanitized["stableId"]
    path = ("regularGalleryStableVisibility", stable)
    (before,) = db.read(txn, path, require_complete=True)
    if before is None:
        return [db.write(path, sanitized | {"revision": 1}, exists=False)]
    prior = before.fields
    revision = prior.get("revision")
    state = prior.get("visibility")
    expected_keys = {"stableId", "visibility", "revision"}
    if state == "current":
        expected_keys |= {"pngSha256", "profileSha256"}
    if (set(prior) != expected_keys or prior.get("stableId") != stable or state not in ("current", "retired")
            or type(revision) is not int or not 0 < revision < 2**63 - 1 or not _version(before.version)
            or (state == "current" and not all(_hex(prior[k]) for k in ("pngSha256", "profileSha256")))):
        raise Unavailable()
    if prior == sanitized | {"revision": revision}:
        return []
    return [db.write(path, sanitized | {"revision": revision + 1}, version=before.version)]


def read_trusted_regular_stable_visibility(db, stable_id, *, enabled=False):
    """Internal digest-only trusted read, not an HTTP/WIF authorizer."""
    return _read_regular_stable_snapshot(db, stable_id, enabled=enabled, with_assets=False)


def read_trusted_regular_stable_assets(db, stable_id, *, enabled=False):
    """Internal trusted bytes only: exact stored assets, never fallback render or reconstruction."""
    return _read_regular_stable_snapshot(db, stable_id, enabled=enabled, with_assets=True)


def read_trusted_regular_public_descriptor(db, stable_id, *, creator_alias_hint=None, enabled=False):
    """Internal public-safe metadata only; never discover or expose a disallowed creator alias."""
    return _read_regular_stable_snapshot(
        db, stable_id, enabled=enabled, with_assets=False,
        with_descriptor=True, creator_alias_hint=creator_alias_hint,
    )


def read_trusted_regular_stable_asset_descriptor(db, stable_id, *, creator_alias_hint=None, enabled=False):
    """Exact saved bytes and independently checked descriptor in one authoritative snapshot."""
    return _read_regular_stable_snapshot(
        db, stable_id, enabled=enabled, with_assets=True,
        with_descriptor=True, creator_alias_hint=creator_alias_hint,
    )


def read_current_regular_catalog_assets(db, txn, design, *, source_version, published_at, catalog_fields=None):
    """Resolve an already reviewed catalog item without starting a second transaction.

    Private server seam only: neither a catalog enumeration nor a grant to
    publish. A missing legacy artifact or version/date mismatch stops output.
    """
    if (getattr(db, "prefix", None) != PREFIX or type(design) is not str
            or DESIGN.fullmatch(design) is None or not _version(source_version)):
        raise Unavailable()
    stamp = _canonical_instant(published_at)
    match = DESIGN.fullmatch(design)
    observed, assets, current_version = _observe_regular_visibility(
        db, txn, match[1], int(match[2]),
        with_assets=True, with_descriptor=True, require_catalog_reverse=True,
        catalog_source=(source_version, catalog_fields) if catalog_fields is not None else None,
    )
    if _canonical_instant(current_version) != _canonical_instant(source_version):
        raise Unavailable()
    record = {name: value for name, value in observed.items() if name != "stableId"} | assets
    if (record["visibility"] != "current"
            or _canonical_instant(record["descriptor"]["publishedAt"]) != stamp):
        raise Unavailable()
    return record


def _read_regular_stable_snapshot(
    db, stable_id, *, enabled, with_assets, with_descriptor=False, creator_alias_hint=None,
):
    if enabled is not True or getattr(db, "prefix", None) != PREFIX or not _hex(stable_id):
        raise Unavailable()

    def read(txn):
        observed, assets, _ = _observe_regular_stable(
            db, txn, stable_id, with_assets=with_assets, with_descriptor=with_descriptor,
            creator_alias_hint=creator_alias_hint,
        )
        return {k: v for k, v in observed.items() if k != "stableId"} | assets, []

    return db.transact(read, read_only=True)


def _observe_regular_stable(db, txn, stable_id, *, with_assets=False, with_descriptor=False, creator_alias_hint=None,
                            expected_binding_key=None):
    (reverse,) = db.read(txn, ("regularGalleryStableReverse", stable_id), require_complete=True)
    if (reverse is None or not _version(reverse.version) or type(reverse.fields.get("schema")) is not int
            or set(reverse.fields) != {"schema", "bindingKey"} or reverse.fields["schema"] != 1
            or not _hex(reverse.fields["bindingKey"])):
        raise Unavailable()
    binding_key = reverse.fields["bindingKey"]
    if expected_binding_key is not None and binding_key != expected_binding_key:
        raise Unavailable()
    (binding,) = db.read(txn, ("regularGalleryStableSlots", binding_key), require_complete=True)
    if binding is None or binding.version != reverse.version or binding.fields.get("stableId") != stable_id:
        raise Unavailable()
    design = binding.fields.get("designId")
    match = DESIGN.fullmatch(design) if type(design) is str else None
    if match is None or _opaque("pointify-regular-private-slot-v1", design) != binding_key:
        raise Unavailable()
    observed, assets, source_version = _observe_regular_visibility(
        db, txn, match[1], int(match[2]), binding_version=binding.version, with_assets=with_assets,
        with_descriptor=with_descriptor, creator_alias_hint=creator_alias_hint,
    )
    if observed["stableId"] != stable_id:
        raise Unavailable()
    return observed, assets, source_version


def _observe_regular_stable_retirement(db, txn, stable_id):
    """Strict retirement-only observation by stable_id when a revocation gate blocks normal reads."""
    (reverse,) = db.read(txn, ("regularGalleryStableReverse", stable_id), require_complete=True)
    if (reverse is None or not _version(reverse.version) or type(reverse.fields.get("schema")) is not int
            or set(reverse.fields) != {"schema", "bindingKey"} or reverse.fields["schema"] != 1
            or not _hex(reverse.fields["bindingKey"])):
        raise Unavailable()
    binding_key = reverse.fields["bindingKey"]
    (binding,) = db.read(txn, ("regularGalleryStableSlots", binding_key), require_complete=True)
    if binding is None or binding.version != reverse.version or binding.fields.get("stableId") != stable_id:
        raise Unavailable()
    design = binding.fields.get("designId")
    match = DESIGN.fullmatch(design) if type(design) is str else None
    if match is None or _opaque("pointify-regular-private-slot-v1", design) != binding_key:
        raise Unavailable()
    observed, assets, effective_version = _observe_regular_gate_retirement(
        db, txn, match[1], int(match[2]), binding_version=binding.version,
    )
    if observed["stableId"] != stable_id or observed["visibility"] != "retired":
        raise Unavailable()
    return observed, assets, effective_version


def _delivery_path(stable):
    if not _hex(stable):
        raise Unavailable()
    return ("regularGalleryDelivery", stable)


def _delivery_row(row, stable):
    if row is None:
        return None
    d = row.fields
    if (set(d) != {"schema", "stableId", "sourceVersion", "visibility", "revision", "state"}
            or type(d.get("schema")) is not int or d["schema"] != 1 or d["stableId"] != stable
            or not _version(row.version) or not _version(d["sourceVersion"])
            or d["visibility"] not in ("current", "retired")
            or d["state"] not in ("pending", "accepted")
            or type(d["revision"]) is not int or not 0 < d["revision"] < 2**63 - 1):
        raise Unavailable()
    return d


def _pending_regular_delivery(db, txn, stable, source_version, visibility, *, require_new=False):
    path = _delivery_path(stable)
    (before,) = db.read(txn, path, require_complete=True)
    prior = _delivery_row(before, stable)
    if prior is not None:
        if require_new or _canonical_instant(prior["sourceVersion"]) > _canonical_instant(source_version):
            raise Unavailable()
        if prior["sourceVersion"] == source_version:
            if prior["visibility"] != visibility:
                raise Unavailable()
            return []
    pending = {"schema": 1, "stableId": stable, "sourceVersion": source_version,
               "visibility": visibility, "revision": 1 if prior is None else prior["revision"] + 1,
               "state": "pending"}
    if before is None:
        return [db.write(path, pending, exists=False)]
    return [db.write(path, pending, version=before.version)]


def _observe_regular_delivery(db, txn, stable):
    observed, _, source_version = _observe_regular_stable(db, txn, stable)
    (row,) = db.read(txn, _delivery_path(stable), require_complete=True)
    pending = _delivery_row(row, stable)
    if (pending is None or pending["sourceVersion"] != source_version
            or pending["visibility"] != observed["visibility"]):
        raise Unavailable()
    return row


def _log_regular_delivery_phase(phase):
    if phase not in ("admission-unavailable", "precheck-unavailable", "send-rejected",
                     "ack-unavailable", "accepted", "already-accepted"):
        return
    try:
        print("pointify-regular-gallery-delivery phase=" + phase, flush=True)
    except Exception:
        pass


@dataclass(frozen=True)
class CommittedRegularChoice:
    """Private immutable admission observation, never an external event wire."""
    stable: str
    source_version: str
    visibility: str
    revision: int
    row_version: str

    @classmethod
    def from_pending(cls, row, stable):
        data = _delivery_row(row, stable)
        if data is None or data["state"] != "pending":
            raise Unavailable()
        return cls(stable, data["sourceVersion"], data["visibility"], data["revision"], row.version)

    def matches_pending(self, row, stable):
        return self == CommittedRegularChoice.from_pending(row, stable)


@dataclass(frozen=True)
class CommittedRegularDispatch:
    """Explicit server-only typed callback; old event dictionaries remain default."""
    callback: object
    owner_redrive: object = None

    def __call__(self, choice):
        if type(choice) is not CommittedRegularChoice or not callable(self.callback):
            return False
        return self.callback(choice) is True


def attempt_regular_delivery(db, stable, dispatch):
    """One on-demand attempt. Accepted means workflow acknowledged, not published."""
    if not callable(dispatch) or not _hex(stable) or getattr(db, "prefix", None) != PREFIX:
        _log_regular_delivery_phase("admission-unavailable")
        return "pending"
    phase = "precheck-unavailable"
    try:
        chosen = db.transact(lambda tx: (_observe_regular_delivery(db, tx, stable), []), read_only=True)
        if chosen.fields["state"] == "accepted":
            _log_regular_delivery_phase("already-accepted")
            return "accepted"
        phase = "send-rejected"
        event = (CommittedRegularChoice.from_pending(chosen, stable) if type(dispatch) is CommittedRegularDispatch
                 else {"kind": "regular", "stableId": stable})
        if dispatch(event) is not True:
            _log_regular_delivery_phase(phase)
            return "pending"

        def acknowledge(tx):
            current = _observe_regular_delivery(db, tx, stable)
            if current.version != chosen.version or current.fields != chosen.fields:
                # A different/newer revision must not be acknowledged by this response.
                same_revision = current.fields == chosen.fields | {"state": "accepted"}
                return ("accepted" if same_revision else "pending"), []
            return "accepted", [db.write(
                _delivery_path(stable), current.fields | {"state": "accepted"}, version=chosen.version,
            )]

        phase = "ack-unavailable"
        result = db.transact(acknowledge)
        _log_regular_delivery_phase("accepted" if result == "accepted" else phase)
        return result
    except Exception:
        # Ambiguous/replaced authority and transport failure remain pending. Never log selectors or creds.
        _log_regular_delivery_phase(phase)
        return "pending"
