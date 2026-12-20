"""Shared private enrollment for confirmed Regular and Expert public creators."""
from dataclasses import dataclass, field
from datetime import datetime, timezone
from hashlib import sha256
import re
from secrets import token_bytes, token_hex

from firestore_server import Timestamp, native_erasure_operation_path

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


def resolve_creator_enrollment(db, tx, alias):
    """Private server lookup, not public eligibility; don't serialize this object.

    Caller must verify an exact current public creator inventory in the same
    snapshot before exposing any name, items, or links.
    """
    if getattr(db, "prefix", None) != PREFIX or not tx or not _check(alias, ALIAS):
        raise CreatorEnrollmentUnavailable()
    reverse, = db.read(tx, _alias_path(alias), require_complete=True)
    if reverse is None or reverse.fields.keys() != {"uid", "generation"}:
        raise CreatorEnrollmentUnavailable()
    uid = reverse.fields.get("uid")
    generation, name = _owner(db, tx, uid)
    if reverse.fields.get("generation") != generation or type(reverse.fields["generation"]) is not int:
        raise CreatorEnrollmentUnavailable()
    owner, = db.read(tx, _private_owner_path(uid, generation), require_complete=True)
    return _scope(alias, owner, reverse, uid, generation, name)
