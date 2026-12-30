"""Shared private enrollment for confirmed Regular and Expert public creators."""
from dataclasses import dataclass, field
from datetime import datetime, timezone
from hashlib import sha256
import re
from secrets import token_bytes, token_hex

from firestore_server import Firestore, Timestamp, native_erasure_operation_path

PREFIX = "projects/pointify-community-preview/databases/(default)/documents"
ALIAS = re.compile(r"[0-9a-f]{32}")
UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
HANDLE = re.compile(
    r"(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|velvet)"
    r"_(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}"
)


class CreatorEnrollmentUnavailable(RuntimeError):
    pass


@dataclass(frozen=True, repr=False)
class PrivateCreatorScope:
    alias: str
    uid: str = field(repr=False)
    generation: int = field(repr=False)
    public_name: str
    cursor_key: bytes = field(repr=False)


def _check(value, pattern):
    return type(value) is str and pattern.fullmatch(value) is not None


def _private_owner_path(uid, generation):
    value = f"pointify-creator-enrollment-v1\n{uid}\n{generation}"
    return ("creatorPortfolioOwnerEnrollments", sha256(value.encode("ascii")).hexdigest())


def _alias_path(alias):
    return ("creatorPortfolioAliasEnrollments", alias)


def _owner(db, tx, uid):
    if getattr(db, "prefix", None) != PREFIX or not tx or not _check(uid, UID):
        raise CreatorEnrollmentUnavailable()
    if type(db) is Firestore and db.creator_guest_alias is not None:
        db.bind_creator_guest_enrollment_uid(uid, tx)
    operations, key = native_erasure_operation_path(uid)
    owner_key = sha256(uid.encode("ascii")).hexdigest()
    community, generation, profile, vector, direct, expert, *blocked = db.read(
        tx, ("config", "community"), ("communityAccountErasureAccountGenerations", uid),
        ("profiles", uid), ("communityVectorAccountVisibility", uid),
        ("communityVectorOwnerVisibility", uid), ("communityAccountVisibility", owner_key),
        (operations, key), (operations, key.upper()),
        ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper()),
        mask=["enabled", "publicReadEnabled", "createdAtMs", "handle", "displayName", "state"],
        require_complete=True,
    )
    if (community is None or community.fields.get("enabled") is not True
            or community.fields.get("publicReadEnabled") is not True or generation is None
            or profile is None or any(row is not None for row in blocked)
            or any(row is not None and row.fields.get("state") != "visible" for row in (vector, direct, expert))):
        raise CreatorEnrollmentUnavailable()
    current, handle = generation.fields.get("createdAtMs"), profile.fields.get("handle")
    if (type(current) is not int or not 0 < current < 253402300800000
            or not _check(handle, HANDLE) or profile.fields.get("displayName") != handle):
        raise CreatorEnrollmentUnavailable()
    if type(db) is Firestore and db.creator_guest_alias is not None:
        db.bind_creator_guest_enrollment_generation(uid, current, tx)
    return current, "@" + handle


def _scope(alias, owner, reverse, uid, generation, name):
    if (not _check(alias, ALIAS) or owner is None or reverse is None
            or owner.fields.keys() != {"alias", "cursorKey"}
            or reverse.fields != {"uid": uid, "generation": generation}
            or owner.fields.get("alias") != alias):
        raise CreatorEnrollmentUnavailable()
    cursor_key = owner.fields.get("cursorKey")
    if type(cursor_key) is not bytes or len(cursor_key) != 32:
        raise CreatorEnrollmentUnavailable()
    return PrivateCreatorScope(alias, uid, generation, name, cursor_key)


def capture_creator_enrollment(
    db, tx, *, uid, verified_publication_origin, expected_generation=None, new_alias=token_hex, new_key=token_bytes,
):
    """Called only by a verified publishing transaction, before its canonical commit.

    Origin is the existing authoritative timestamp of the reviewed request (Expert)
    or canonical source incarnation (Regular), never a public publication date.
    The caller must already know uid from the authenticated publish authority.
    Return internal scope and create-only private writes for that same transaction.
    """
    generation, name = _owner(db, tx, uid)
    if (type(verified_publication_origin) is not Timestamp
            or (expected_generation is not None and (type(expected_generation) is not int
                                                     or expected_generation != generation))):
        raise CreatorEnrollmentUnavailable()
    now = datetime.fromisoformat(verified_publication_origin.value.replace("Z", "+00:00"))
    if now.tzinfo is None or now.utcoffset() != timezone.utc.utcoffset(now):
        raise CreatorEnrollmentUnavailable()
    delta = now - datetime(1970, 1, 1, tzinfo=timezone.utc)
    origin_ms = ((delta.days * 86400 + delta.seconds) * 1000 + delta.microseconds // 1000)
    if origin_ms < generation:
        raise CreatorEnrollmentUnavailable()
    owner_path = _private_owner_path(uid, generation)
    owner, = db.read(tx, owner_path, require_complete=True)
    if owner is not None:
        alias = owner.fields.get("alias")
        if not _check(alias, ALIAS):
            raise CreatorEnrollmentUnavailable()
        reverse, = db.read(tx, _alias_path(alias), require_complete=True)
        return _scope(alias, owner, reverse, uid, generation, name), []
    alias, key = new_alias(16), new_key(32)
    if not _check(alias, ALIAS) or type(key) is not bytes or len(key) != 32:
        raise CreatorEnrollmentUnavailable()
    reverse, = db.read(tx, _alias_path(alias), require_complete=True)
    if reverse is not None:
        raise CreatorEnrollmentUnavailable()  # Never claim somebody else's alias.
    return PrivateCreatorScope(alias, uid, generation, name, key), [
        db.write(owner_path, {"alias": alias, "cursorKey": key}, exists=False),
        db.write(_alias_path(alias), {"uid": uid, "generation": generation}, exists=False),
    ]


def _legacy_creator_identity(db, tx, alias):
    if getattr(db, "prefix", None) != PREFIX or not tx or not _check(alias, ALIAS):
        raise CreatorEnrollmentUnavailable()
    binding, card, cfg = db.read(
        tx, ("publicCreatorIndexBindings", alias), ("publicCreatorProfiles", alias), ("config", "community"),
        require_complete=True,
    )
    if binding is None or card is None or cfg is None or cfg.fields.get("publicCreatorSplitEnabled") is not True:
        raise CreatorEnrollmentUnavailable()
    data = binding.fields
    items = data.get("items")
    uid = data.get("uid")
    if (set(data) != {"schema", "uid", "generation", "vectorMarker", "ownerMarker", "items"}
            or type(data["schema"]) is not int or data["schema"] != 1 or not _check(uid, UID)
            or type(data["generation"]) is not int
            or type(data["vectorMarker"]) is not bool or type(data["ownerMarker"]) is not bool
            or type(items) is not list or not 1 <= len(items) <= 2
            or not all(_check(item, ALIAS) for item in items) or len(set(items)) != len(items)):
        raise CreatorEnrollmentUnavailable()
    generation, name = _owner(db, tx, uid)
    if data["generation"] != generation or card.fields != {"alias": alias, "name": name, "items": items}:
        raise CreatorEnrollmentUnavailable()
    if type(db) is Firestore and db.creator_guest_alias is not None:
        db.creator_guest_dependencies.items(items)
    markers = db.read(tx, ("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid),
                      mask=["state"], require_complete=True)
    if any((marker is not None) is not data[flag] or
           (marker is not None and marker.fields.get("state") != "visible")
           for marker, flag in zip(markers, ("vectorMarker", "ownerMarker"), strict=True)):
        raise CreatorEnrollmentUnavailable()

    for item in items:
        item_binding, label = db.read(
            tx, ("publicCreatorIndexBindings", alias, "items", item),
            ("publicCreatorProfiles", alias, "items", item), require_complete=True,
        )
        if item_binding is None or label is None:
            continue
        inner = item_binding.fields
        slot = inner.get("slot")
        published = inner.get("publishedAt")
        if (set(inner) != {"schema", "uid", "generation", "slot", "publishedAt", "vectorMarker", "ownerMarker"}
                or any(type(inner[k]) is not type(data[k]) or inner[k] != data[k]
                       for k in ("schema", "uid", "generation", "vectorMarker", "ownerMarker"))
                or type(slot) is not str or re.fullmatch(r"(?:10|[1-9])", slot) is None
                or type(published) is not Timestamp or label.fields != {"id": item, "title": "Pointer " + slot}):
            continue
        if type(db) is Firestore and db.creator_guest_alias is not None:
            db.creator_guest_dependencies.legacy_alias_source(uid, uid + "_" + slot)
        (design,) = db.read(tx, ("designs", uid + "_" + slot),
                           mask=["ownerUid", "slot", "status", "version", "hasImage", "publishedAt", "title"],
                           require_complete=True)
        if (design is not None and design.fields == {
            "ownerUid": uid, "slot": slot, "status": "published", "version": 1, "hasImage": False,
            "publishedAt": published, "title": "Pointer " + slot,
        } and type(design.fields["version"]) is int):
            return uid, generation, name
    raise CreatorEnrollmentUnavailable()


def enroll_existing_public_creator(db, alias, *, new_key=token_bytes):
    """Explicit operator-only migration; never invoked by the public GET handler."""
    def migrate(tx):
        uid, generation, name = _legacy_creator_identity(db, tx, alias)
        owner_path = _private_owner_path(uid, generation)
        owner, reverse = db.read(tx, owner_path, _alias_path(alias), require_complete=True)
        if owner is not None:
            canonical = owner.fields.get("alias")
            if not _check(canonical, ALIAS):
                raise CreatorEnrollmentUnavailable()
            if canonical == alias:
                _scope(alias, owner, reverse, uid, generation, name)
            else:
                if reverse is not None:
                    raise CreatorEnrollmentUnavailable()
                (canonical_reverse,) = db.read(tx, _alias_path(canonical), require_complete=True)
                _scope(canonical, owner, canonical_reverse, uid, generation, name)
            return "existing", []
        if reverse is not None:
            raise CreatorEnrollmentUnavailable()
        key = new_key(32)
        if type(key) is not bytes or len(key) != 32:
            raise CreatorEnrollmentUnavailable()
        return "linked", [
            db.write(owner_path, {"alias": alias, "cursorKey": key}, exists=False),
            db.write(_alias_path(alias), {"uid": uid, "generation": generation}, exists=False),
        ]

    return db.transact(migrate)


def resolve_creator_enrollment(db, tx, alias):
    """Private server lookup, not public eligibility; don't serialize this object.

    Caller must verify an exact current public creator inventory in the same
    snapshot before exposing any name, items, or links.
    """
    if getattr(db, "prefix", None) != PREFIX or not tx or not _check(alias, ALIAS):
        raise CreatorEnrollmentUnavailable()
    reverse, = db.read(tx, _alias_path(alias), require_complete=True)
    if reverse is None:
        legacy_uid, legacy_generation, legacy_name = _legacy_creator_identity(db, tx, alias)
        (canonical_owner,) = db.read(tx, _private_owner_path(legacy_uid, legacy_generation), require_complete=True)
        canonical = canonical_owner.fields.get("alias") if canonical_owner else None
        if not _check(canonical, ALIAS) or canonical == alias:
            raise CreatorEnrollmentUnavailable()
        if type(db) is Firestore and db.creator_guest_alias is not None:
            if (canonical_owner.fields.keys() != {"alias", "cursorKey"}
                    or type(canonical_owner.fields.get("cursorKey")) is not bytes
                    or len(canonical_owner.fields["cursorKey"]) != 32):
                raise CreatorEnrollmentUnavailable()
            db.bind_creator_guest_canonical_alias(canonical, tx)
        (canonical_reverse,) = db.read(tx, _alias_path(canonical), require_complete=True)
        canonical_scope = _scope(
            canonical, canonical_owner, canonical_reverse, legacy_uid, legacy_generation, legacy_name,
        )
        return PrivateCreatorScope(alias, legacy_uid, legacy_generation, legacy_name, canonical_scope.cursor_key)
    if reverse.fields.keys() != {"uid", "generation"}:
        raise CreatorEnrollmentUnavailable()
    uid = reverse.fields.get("uid")
    generation, name = _owner(db, tx, uid)
    if reverse.fields.get("generation") != generation or type(reverse.fields["generation"]) is not int:
        raise CreatorEnrollmentUnavailable()
    owner, = db.read(tx, _private_owner_path(uid, generation), require_complete=True)
    return _scope(alias, owner, reverse, uid, generation, name)


def resolve_existing_creator_enrollment_for_owner(db, tx, uid):
    """Read an already enrolled, current owner; no alias creation or public eligibility.

    The caller must prove exact public source ownership and the current public
    inventory in this same transaction before returning public data.
    """
    generation, name = _owner(db, tx, uid)
    (owner,) = db.read(tx, _private_owner_path(uid, generation), require_complete=True)
    alias = owner.fields.get("alias") if owner is not None else None
    if not _check(alias, ALIAS):
        raise CreatorEnrollmentUnavailable()
    (reverse,) = db.read(tx, _alias_path(alias), require_complete=True)
    if reverse is None or type(reverse.fields.get("generation")) is not int:
        raise CreatorEnrollmentUnavailable()
    return _scope(alias, owner, reverse, uid, generation, name)
