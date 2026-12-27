"""UNMOUNTED source-only policy for exact protected Expert attribution v2.

No existing Firestore transport imports this module. The activation seam is a
future separately reviewed owner-only authenticated library producer. Its
private continuation must be created from the already verified *current*
Expert source in the same complete catalog transaction, advance only from
exact Firestore reads, and never be constructed from a request or public alias.
This predicate deliberately does not union catalog and guest creator scopes.
"""
from dataclasses import dataclass, field
from hashlib import sha256
import re

from creator_portfolio_enrollment import _private_owner_path, _alias_path
from firebase_library_source_snapshot import PREFIX, _transaction
from firestore_server import native_erasure_operation_path

HEX = re.compile(r"[a-f0-9]{64}")
UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
ALIAS = re.compile(r"[a-f0-9]{32}")
OWNER_MASK = ("enabled", "publicReadEnabled", "createdAtMs", "handle", "displayName", "state")
REGULAR_MASK = ("ownerUid", "slot", "status", "publishedAt", "createdAt")
EXPERT_FIELDS = ("ownerKey", "status", "publicationVisibility", "publishedAt")


def _match(value, pattern):
    return type(value) is str and pattern.fullmatch(value) is not None


def _path(path):
    return PREFIX + "/" + "/".join(path)


@dataclass(frozen=True, repr=False)
class _DerivedCreatorRead:
    # Private owner-only continuation; no public serialization or logging.
    transaction: str = field(repr=False)
    publication: str = field(repr=False)
    uid: str = field(repr=False)
    generation: int = field(repr=False)
    alias: str | None = field(default=None, repr=False)
    eligible_regular: tuple = field(default=(), repr=False)
    expert_page: int = field(default=0, repr=False)
    previous_expert: str | None = field(default=None, repr=False)


def _valid_context(scope):
    return (type(scope) is _DerivedCreatorRead and _transaction(scope.transaction)
            and _match(scope.publication, HEX) and _match(scope.uid, UID)
            and type(scope.generation) is int and 0 < scope.generation < 253402300800000
            and (scope.alias is None or _match(scope.alias, ALIAS))
            and type(scope.eligible_regular) is tuple
            and all(type(slot) is int and 1 <= slot <= 10 for slot in scope.eligible_regular)
            and scope.eligible_regular == tuple(sorted(set(scope.eligible_regular)))
            and type(scope.expert_page) is int and 0 <= scope.expert_page < 8
            and ((scope.expert_page == 0 and scope.previous_expert is None)
                 or (scope.expert_page > 0 and _match(scope.previous_expert, HEX))))


def _owner_docs(uid):
    operations, key = native_erasure_operation_path(uid)
    owner_key = sha256(uid.encode("ascii")).hexdigest()
    return [("config", "community"), ("communityAccountErasureAccountGenerations", uid),
            ("profiles", uid), ("communityVectorAccountVisibility", uid),
            ("communityVectorOwnerVisibility", uid), ("communityAccountVisibility", owner_key),
            (operations, key), (operations, key.upper()),
            ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper())]


def _probe_docs(uid, slots):
    result = []
    for slot in slots:
        ident = uid + "_" + str(slot)
        stable = sha256(("pointify-regular-private-slot-v1\n" + ident).encode("ascii")).hexdigest()
        result.extend((("regularGalleryHeads", ident), ("regularGalleryStableSlots", stable)))
    return result


def _batch(tx, paths, mask=None):
    result = {"documents": [_path(path) for path in paths], "transaction": tx}
    if mask is not None:
        result["mask"] = {"fieldPaths": list(mask)}
    return result


def _expert_query(scope):
    owner_key = sha256(scope.uid.encode("ascii")).hexdigest()
    query = {"from": [{"collectionId": "expertV2PublicMedia"}],
             "select": {"fields": [{"fieldPath": key} for key in EXPERT_FIELDS]},
             "where": {"fieldFilter": {"field": {"fieldPath": "ownerKey"}, "op": "EQUAL",
                                        "value": {"stringValue": owner_key}}},
             "orderBy": [{"field": {"fieldPath": "__name__"}, "direction": "ASCENDING"}], "limit": 16}
    if scope.previous_expert is not None:
        query["startAt"] = {"values": [{"referenceValue": _path(("expertV2PublicMedia", scope.previous_expert))}],
                            "before": False}
    return {"transaction": scope.transaction, "structuredQuery": query}


def allows_expert_attribution_extension(method, suffix, body, *, scope=None, enabled=False):
    """Only extra reads missing from current protected catalog allowlist.

    Caller must first admit existing owner-only OIDC and a private current
    source proof. Disabled/missing scope never admits even one read. No
    begin/commit/rollback, general document access, write, or arbitrary query.
    """
    if (enabled is not True or not _valid_context(scope) or method != "POST" or type(body) is not dict
            or body.get("transaction") != scope.transaction):
        return False
    if suffix == ":runQuery":
        # JSON equality treats bool as int; check the exact integer query limit.
        return (type(body.get("structuredQuery")) is dict
                and type(body["structuredQuery"].get("limit")) is int and body == _expert_query(scope))
    if suffix != ":batchGet":
        return False
    tx, uid = scope.transaction, scope.uid
    allowed = [_batch(tx, _owner_docs(uid), OWNER_MASK),
               _batch(tx, [_private_owner_path(uid, scope.generation)]),
               _batch(tx, [("config", "expertRecipeQueue")], ("enabled",)),
               _batch(tx, [("designs", uid + "_" + str(slot)) for slot in range(1, 11)], REGULAR_MASK)]
    if scope.alias is not None:
        allowed.append(_batch(tx, [_alias_path(scope.alias)]))
    if scope.eligible_regular:
        paths = _probe_docs(uid, scope.eligible_regular)
        allowed.extend(_batch(tx, paths[offset:offset + 16], ("schema",))
                       for offset in range(0, len(paths), 16))
    return any(body == expected for expected in allowed)
