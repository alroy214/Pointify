"""Private, unmounted Regular v2 sender/receiver adapter; never a public API.

Sender must receive the stable selector from the existing committed native
server callback, not from app content. Consumer must authenticate using the
existing exact Gallery App-event writer claims before calling receive_current.
No new transport authority, dispatch, writes, or workflow activation here.
Public names are finite system-generated labels from exact canonical vector
colors/shapes; no local name, source title, prompt, or other user free text.
Current publication remains unchanged; retirement is a separate unmounted lane.
"""
from dataclasses import dataclass
from hashlib import sha256
import json
import re

from creator_portfolio_enrollment import _private_owner_path, resolve_creator_enrollment
from creator_portfolio_guest import _opaque
from gallery_event_v2_contract import (
    EventEnvelope, ObservedCommittedMarker, classify_against_current, prepare_envelope,
)
from regular_firestore_contract import (
    DESIGN, PREFIX, CommittedRegularChoice, _delivery_path, _delivery_row, _hex, _observe_regular_visibility,
)

_ALIAS = re.compile(r"[a-f0-9]{32}")
_MAX_WIRE = 768


def _need(ok):
    if not ok:
        raise ValueError("regular-event-unavailable")


def _json(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode("ascii")


def _hash(value):
    return sha256(_json(value)).hexdigest()


def _is_alias(value):
    return type(value) is str and _ALIAS.fullmatch(value) is not None


def _pairs(items):
    value = dict(items)
    _need(len(value) == len(items))
    return value


@dataclass(frozen=True, repr=False)
class PublicLocator:
    creator_alias: str
    publication_id: str

    def wake(self):
        _need(_is_alias(self.creator_alias) and _is_alias(self.publication_id))
        return _hash({"domain": "pointify-public-regular-event-v2", "creatorAlias": self.creator_alias,
                      "publicationId": self.publication_id})


# Versioned finite vocabulary. Display labels are not identity; distinct markers
# may share a label. Existing reviewed historical names remain separate overrides.
NAME_POLICY = "regular-color-shape-v1"
_SHAPE_LABELS = {
    "Arrow": "Arrow", "ClassicArrow": "Classic Arrow", "SlimArrow": "Slim Arrow",
    "LinkHand": "Link Hand", "TextBeam": "Text Beam", "Dot": "Dot", "Ring": "Ring",
    "Diamond": "Diamond", "Triangle": "Triangle", "Cross": "Cross", "ModernDex": "Modern DeX",
}
_PALETTE = (
    ("Black", 0x101010), ("Charcoal", 0x30353A), ("Slate", 0x65717B),
    ("Silver", 0xB0B6BE), ("White", 0xFFFFFF), ("Ivory", 0xFFF3D8),
    ("Red", 0xCC383C), ("Coral", 0xF0785B), ("Amber", 0xDFA84C), ("Gold", 0xF2CD50),
    ("Olive", 0x7E893A), ("Emerald", 0x249761), ("Mint", 0x86C8AB), ("Teal", 0x2D9FA3),
    ("Aqua", 0x5CCBDE), ("Blue", 0x447ACF), ("Navy", 0x223968), ("Violet", 0x8358C6),
    ("Lavender", 0xC0ACDF), ("Rose", 0xD46A9B), ("Brown", 0x80513A),
)
_NEUTRAL = frozenset({"Black", "Charcoal", "Slate", "Silver", "White"})
_PROFILE_KEYS = frozenset({"format", "version", "name", "shape", "fill", "outline", "size", "stroke",
                           "opacity", "x", "y", "image"})


def _color(argb):
    _need(type(argb) is int and -16777216 <= argb <= -1)
    rgb = argb & 0xFFFFFF

    def distance(entry):
        return sum((((rgb >> shift) & 255) - ((entry[1] >> shift) & 255)) ** 2 for shift in (16, 8, 0))

    # Ordered table is the explicit tie-break; no randomness or locale.
    return min(_PALETTE, key=distance)[0]


def generated_regular_title(profile, expected_digest):
    """Pure, receipt-bound naming from the canonical public vector profile only."""
    _need(type(profile) is bytes and 0 < len(profile) <= 8192 and _hex(expected_digest)
          and sha256(profile).hexdigest() == expected_digest)
    value = json.loads(profile.decode("utf-8"), object_pairs_hook=_pairs)
    _need(type(value) is dict and set(value) == _PROFILE_KEYS and value["format"] == "pointify-profile"
          and type(value["version"]) is int and value["version"] == 1 and value["image"] is None
          and value["name"] == "Community cursor" and type(value["shape"]) is str
          and value["shape"] in _SHAPE_LABELS)
    fill, outline = _color(value["fill"]), _color(value["outline"])
    color = outline if fill in _NEUTRAL and outline not in _NEUTRAL else fill
    title = color + " " + _SHAPE_LABELS[value["shape"]]
    _need(1 <= len(title) <= 40)
    return title


@dataclass(frozen=True, repr=False)
class RegularEvent:
    locator: PublicLocator
    envelope: EventEnvelope
    metadata: dict
    png: bytes
    profile: bytes

    def dispatch_inputs(self):
        """New declared GitHub workflow input; never include private stable selector."""
        _need(self.envelope.kind == "regular" and self.envelope.visibility == "current"
              and self.envelope.wake == self.locator.wake())
        wire = {"creatorAlias": self.locator.creator_alias, "publicationId": self.locator.publication_id,
                "event": self.envelope.wire()}
        payload = _json(wire)
        _need(0 < len(payload) <= _MAX_WIRE)
        return {"event": payload.decode("ascii")}


def _decode(raw, *, visibility="current"):
    _need(type(raw) is str and raw.isascii() and 0 < len(raw) <= _MAX_WIRE)
    value = json.loads(raw, object_pairs_hook=_pairs)
    _need(type(value) is dict and set(value) == {"creatorAlias", "publicationId", "event"}
          and _json(value).decode("ascii") == raw)
    locator = PublicLocator(value["creatorAlias"], value["publicationId"])
    event = value["event"]
    _need(type(event) is dict and set(event) == {
        "schema", "kind", "wake", "revision", "fence", "visibility", "commitment"}
        and type(event["schema"]) is int and event["schema"] == 2)
    envelope = EventEnvelope(event["kind"], event["wake"], event["revision"], event["fence"],
                             event["visibility"], event["commitment"])
    _need(envelope.kind == "regular" and envelope.visibility == visibility
          and envelope.wake == locator.wake() and envelope.wire() == event)
    return locator, envelope


def _locator(scope, slot):
    return PublicLocator(scope.alias, _opaque(scope, "regular", f"{scope.uid}_{slot}"))


def _read_current(db, tx, scope, slot, *, expected_stable=None, expected_choice=None):
    _need(type(slot) is int and 1 <= slot <= 10)
    observed, assets, version = _observe_regular_visibility(
        db, tx, scope.uid, slot, with_assets=True, with_descriptor=True, require_catalog_reverse=True,
    )
    stable = observed.get("stableId")
    _need(_hex(stable) and (expected_stable is None or stable == expected_stable)
          and observed.get("visibility") == "current" and set(assets) == {"png", "profile", "descriptor"})
    row, = db.read(tx, _delivery_path(stable), require_complete=True)
    delivery = _delivery_row(row, stable)
    _need(delivery is not None and delivery["visibility"] == "current" and delivery["sourceVersion"] == version)
    if expected_choice is not None:
        _need(type(expected_choice) is CommittedRegularChoice and expected_choice.visibility == "current"
              and expected_choice.matches_pending(row, stable))
    title = generated_regular_title(assets["profile"], observed.get("profileSha256"))
    descriptor = assets["descriptor"]
    stem = "cursor-" + sha256(("pointify-regular-descriptor-stem-v1\n" + stable).encode("ascii")).hexdigest()
    _need(type(descriptor) is dict and set(descriptor) == {"kind", "stem", "caption", "publishedAt"}
          and descriptor["kind"] == "vector" and descriptor["stem"] == stem and descriptor["caption"] == "Vector")
    locator = _locator(scope, slot)
    meta = {"kind": "vector", "stem": stem, "title": title, "namePolicy": NAME_POLICY, "creatorAlias": scope.alias,
            "creatorName": scope.public_name, "publicationId": locator.publication_id,
            "publishedAt": descriptor["publishedAt"]}
    metadata_digest = _hash(meta)
    # Private native selector/receipt timestamp never crosses the workflow boundary.
    fence = _hash({"domain": "pointify-regular-source-fence-v2", "stable": stable,
                   "version": version, "deliveryRevision": delivery["revision"], "metadata": metadata_digest,
                   "png": observed.get("pngSha256"), "profile": observed.get("profileSha256")})
    envelope = prepare_envelope(ObservedCommittedMarker(
        "regular", locator.wake(), delivery["revision"], fence, "current", True, True,
        png=assets["png"], recipe_or_profile=assets["profile"], png_sha256=observed.get("pngSha256"),
        recipe_or_profile_sha256=observed.get("profileSha256"), public_metadata_sha256=metadata_digest,
    ), enabled=True)
    return RegularEvent(locator, envelope, meta, assets["png"], assets["profile"])


def _prepare_from_stable(db, stable, reader, visibility, *, enabled=False, expected_choice=None):
    _need(enabled is True and getattr(db, "prefix", None) == PREFIX and _hex(stable))
    if expected_choice is not None:
        _need(type(expected_choice) is CommittedRegularChoice and expected_choice.stable == stable
              and expected_choice.visibility == visibility)

    def read(tx):
        reverse, = db.read(tx, ("regularGalleryStableReverse", stable), require_complete=True)
        _need(reverse is not None and set(reverse.fields) == {"schema", "bindingKey"}
              and reverse.fields["schema"] == 1 and _hex(reverse.fields["bindingKey"]))
        binding, = db.read(tx, ("regularGalleryStableSlots", reverse.fields["bindingKey"]), require_complete=True)
        _need(binding is not None and binding.version == reverse.version and binding.fields.get("stableId") == stable)
        ident, generation = binding.fields.get("designId"), binding.fields.get("authGeneration")
        match = DESIGN.fullmatch(ident) if type(ident) is str else None
        _need(match is not None and type(generation) is int and generation > 0)
        uid, slot = match[1], int(match[2])
        owner, = db.read(tx, _private_owner_path(uid, generation), require_complete=True)
        _need(owner is not None and _is_alias(owner.fields.get("alias")))
        scope = resolve_creator_enrollment(db, tx, owner.fields["alias"])
        _need(scope.uid == uid and scope.generation == generation)
        result = reader(db, tx, scope, slot, expected_stable=stable, expected_choice=expected_choice)
        return result, []

    return db.transact(read, read_only=True)


def _receive_for_locator(db, raw, reader, visibility, *, enabled=False):
    _need(enabled is True and getattr(db, "prefix", None) == PREFIX)
    locator, candidate = _decode(raw, visibility=visibility)

    def read(tx):
        scope = resolve_creator_enrollment(db, tx, locator.creator_alias)
        owner, = db.read(tx, _private_owner_path(scope.uid, scope.generation), require_complete=True)
        _need(scope.alias == locator.creator_alias and owner is not None
              and owner.fields.get("alias") == scope.alias)
        slots = [slot for slot in range(1, 11) if _locator(scope, slot) == locator]
        _need(len(slots) == 1)
        result = reader(db, tx, scope, slots[0])
        _need(result.locator == locator and classify_against_current(candidate, result.envelope) == "apply")
        return result, []

    return db.transact(read, read_only=True)

def prepare_from_committed(db, stable, *, enabled=False, expected_choice=None):
    """Existing current-only trusted post-commit seam."""
    return _prepare_from_stable(db, stable, _read_current, "current", enabled=enabled,
                                expected_choice=expected_choice)


def receive_current(db, raw, *, enabled=False):
    """Existing current-only trusted authenticated receiver; never fallback."""
    return _receive_for_locator(db, raw, _read_current, "current", enabled=enabled)


@dataclass(frozen=True, repr=False)
class RetiredRegularEvent:
    locator: PublicLocator
    envelope: EventEnvelope
    stem: str

    def wire(self):
        _need(self.envelope.kind == "regular" and self.envelope.visibility == "retired"
              and self.envelope.wake == self.locator.wake()
              and type(self.stem) is str and re.fullmatch(r"cursor-[a-f0-9]{64}", self.stem))
        wire = {"creatorAlias": self.locator.creator_alias, "publicationId": self.locator.publication_id,
                "event": self.envelope.wire()}
        payload = _json(wire)
        _need(0 < len(payload) <= _MAX_WIRE)
        return payload.decode("ascii")

    def receipt(self):
        """Exact authenticated proof only. No old asset bytes, title, UID or private source version."""
        self.wire()
        return {"schema": 2, "kind": "retired-regular-event", "locator": self.envelope.wake,
                "event": self.envelope.wire(), "stem": self.stem}


def _read_retired(db, tx, scope, slot, *, expected_stable=None, expected_choice=None):
    # Positive same-generation native ownerManualHide only. No missing/erased/inconclusive
    # record is retirement authority; no original PNG/profile or replacement reads.
    _need(type(slot) is int and 1 <= slot <= 10)
    observed, assets, version = _observe_regular_visibility(
        db, tx, scope.uid, slot, with_assets=False, with_descriptor=False, require_catalog_reverse=True,
    )
    stable = observed.get("stableId")
    _need(_hex(stable) and (expected_stable is None or stable == expected_stable)
          and observed == {"stableId": stable, "visibility": "retired"} and not assets)
    row, = db.read(tx, _delivery_path(stable), require_complete=True)
    delivery = _delivery_row(row, stable)
    _need(delivery is not None and delivery["visibility"] == "retired" and delivery["sourceVersion"] == version)
    if expected_choice is not None:
        _need(type(expected_choice) is CommittedRegularChoice and expected_choice.visibility == "retired"
              and expected_choice.matches_pending(row, stable))
    stem = "cursor-" + sha256(("pointify-regular-descriptor-stem-v1\n" + stable).encode("ascii")).hexdigest()
    locator = _locator(scope, slot)
    # The public wake is an enrolled owner+slot, not an incarnation. Bind the distinct
    # stable-derived stem in the authenticated retirement proof as well as its opaque fence.
    fence = _hash({"domain": "pointify-regular-retired-source-fence-v2", "stable": stable,
                   "generation": scope.generation, "slot": slot, "version": version,
                   "deliveryRevision": delivery["revision"], "stem": stem, "wake": locator.wake()})
    envelope = prepare_envelope(ObservedCommittedMarker(
        "regular", locator.wake(), delivery["revision"], fence, "retired", True,
    ), enabled=True)
    return RetiredRegularEvent(locator, envelope, stem)


def prepare_retired_from_committed(db, choice, *, enabled=False):
    """Unmounted: only an actual chosen pending retired row can issue this wire."""
    _need(type(choice) is CommittedRegularChoice and choice.visibility == "retired")
    return _prepare_from_stable(db, choice.stable, _read_retired, "retired", enabled=enabled,
                                expected_choice=choice)


def receive_retired(db, raw, *, enabled=False):
    """Unmounted: re-prove positive retirement in a fresh bounded read-only transaction.

    This is not a write grant. The future planner must require the prior typed
    current record's same wake AND stem, exact recorded asset identities, and a
    newer logical revision. Absence of prior ledger proof is unavailable.
    """
    return _receive_for_locator(db, raw, _read_retired, "retired", enabled=enabled)
