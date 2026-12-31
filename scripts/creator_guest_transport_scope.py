"""Exact read-only selector scope for one verified public creator portfolio.

Separate from fixed catalog scope. Enrollment/canonical proofs still own authority;
this transport denies unrelated operations and owner paths before network access.
"""
import re
from hashlib import sha256

from firestore_server import native_erasure_operation_path

PREFIX = "projects/pointify-community-preview/databases/(default)/documents"
ALIAS = re.compile(r"[a-f0-9]{32}")
HEX = re.compile(r"[a-f0-9]{64}")
CASE_HEX = re.compile(r"[A-Fa-f0-9]{64}")
UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
DESIGN = re.compile(r"([A-Za-z0-9_-]{1,128})_(?:[1-9]|10)")
JOB = re.compile(r"[a-f0-9]{64}-[A-Za-z0-9_-]{1,128}")
OWNER_ROWS = {"communityAccountErasureAccountGenerations", "profiles", "communityVectorAccountVisibility",
              "communityVectorOwnerVisibility"}
ERASURE_ROWS = {"communityAccountErasureOperations", "communityAccountErasureOwnerFences"}
MEDIA = {"regularGalleryCanonicalPng", "regularGalleryCanonicalProfile"}
REPLACEMENT = {"regularGalleryReplacementHeads", "regularGalleryReplacementOperations"}
NATIVE = {"regularGalleryStableSlots", "regularGalleryStableReverse", "regularGalleryOperations",
          "regularGalleryFinalOperations", "regularGalleryCurrent"} | MEDIA | REPLACEMENT
EXPERT = ("ownerKey", "status", "publicationVisibility", "publishedAt")
EXPERT_MEDIA = EXPERT + ("mime", "payload", "sha256", "hotspotX", "hotspotY")
REGULAR = ("ownerUid", "slot", "status", "publishedAt", "createdAt")
LEGACY = ("status", "ownerUid", "publishedAt", "hasImage", "version", "pointer", "title")
LEGACY_ALIAS = ("ownerUid", "slot", "status", "version", "hasImage", "publishedAt", "title")
OWNER = ("enabled", "publicReadEnabled", "createdAtMs", "handle", "displayName", "state")


def _matches(regex, value):
    return type(value) is str and regex.fullmatch(value) is not None


def _path(name):
    if type(name) is not str or not name.startswith(PREFIX + "/"):
        return ()
    return tuple(name[len(PREFIX) + 1:].split("/"))


def _owner_path(collection, ident, owner):
    if collection in OWNER_ROWS:
        return _matches(UID, ident) and (owner is None or ident == owner)
    if collection in ERASURE_ROWS:
        return _matches(CASE_HEX, ident) and (owner is None or ident in {
            native_erasure_operation_path(owner)[1], native_erasure_operation_path(owner)[1].upper()})
    if collection == "communityAccountVisibility":
        return _matches(HEX, ident) and (owner is None or ident == sha256(owner.encode("ascii")).hexdigest())
    return False


def _owner_group(paths, owner):
    if len(paths) != 10 or paths[0] != ("config", "community") or len(paths[1]) != 2:
        return False
    uid = paths[1][1]
    if not _matches(UID, uid) or (owner is not None and owner != uid):
        return False
    _, erase = native_erasure_operation_path(uid)
    expected = (("config", "community"), ("communityAccountErasureAccountGenerations", uid),
                ("profiles", uid), ("communityVectorAccountVisibility", uid),
                ("communityVectorOwnerVisibility", uid),
                ("communityAccountVisibility", sha256(uid.encode("ascii")).hexdigest()),
                ("communityAccountErasureOperations", erase), ("communityAccountErasureOperations", erase.upper()),
                ("communityAccountErasureOwnerFences", erase), ("communityAccountErasureOwnerFences", erase.upper()))
    return paths == expected


def _design(ident, owner):
    return _matches(DESIGN, ident) and (owner is None or DESIGN.fullmatch(ident)[1] == owner)


def _single(paths, group):
    return len(paths) == 1 and paths[0][0] in group and len(paths[0]) == 2


def _masked(paths, mask, owner, publication, enrollment_uid, deps):
    if mask in (REVERSE_MASK, RECEIPT_MASK, REPLACEMENT_MASK):
        return deps is not None and owner is not None and all((p, mask) in deps.witnesses for p in paths)
    if mask == ("enabled", "publicReadEnabled"):
        return paths == (("config", "community"),)  # strong anchor
    if mask == OWNER:
        return enrollment_uid is not None and len(paths) == 10 and _owner_group(paths, enrollment_uid)
    if mask == ("state",):
        return (len(paths) == 2 and len(paths[0]) == len(paths[1]) == 2 and paths[0][1] == paths[1][1]
                and paths[0][0] == "communityVectorAccountVisibility" and paths[1][0] == "communityVectorOwnerVisibility"
                and enrollment_uid is not None and _owner_path(*paths[0], enrollment_uid) and _owner_path(*paths[1], enrollment_uid))
    if mask == ("state", "createdAtMs") and owner is not None:
        _, erase = native_erasure_operation_path(owner)
        return paths == (("communityAccountErasureOperations", erase), ("communityAccountErasureOperations", erase.upper()),
                         ("communityAccountErasureOwnerFences", erase), ("communityAccountErasureOwnerFences", erase.upper()),
                         ("communityVectorAccountVisibility", owner), ("communityVectorOwnerVisibility", owner))
    if mask == LEGACY_ALIAS:
        return (enrollment_uid is not None and deps is not None and _single(paths, {"designs"})
                and _design(paths[0][1], enrollment_uid) and paths[0][1] in deps.legacy_alias_sources)
    if owner is None:
        return False
    if mask == REGULAR:
        return paths == tuple(("designs", owner+"_"+str(i)) for i in range(1,11))
    if mask == LEGACY:
        return deps is not None and _single(paths, {"designs"}) and paths[0][1] in deps.slots
    if mask == ("schema",):
        if deps is None:
            return False
        stable = {sha256(("pointify-regular-private-slot-v1\n"+ident).encode("ascii")).hexdigest() for ident in deps.slots}
        return all(len(p) == 2 and ((p[0] == "regularGalleryHeads" and p[1] in deps.slots) or
                   (p[0] == "regularGalleryStableSlots" and p[1] in stable)) for p in paths)
    if mask == ("enabled",):
        return paths == (("config", "expertRecipeQueue"),)
    if mask == ("ownerUid",):
        owner_prefix = sha256(owner.encode("ascii")).hexdigest()+"-"
        if (publication is None and deps is not None and deps.owner == owner
                and type(deps.generation) is int and deps.generation > 0 and 2 <= len(deps.expert_batch) <= 8):
            # Require precisely one deterministic private-review path per already
            # admitted same-owner publication; a missing/duplicate subset fails.
            return (len(paths) == len(deps.expert_batch)
                    and all(len(p) == 2 and p[0] == "expertV2PrivateReviews" and _matches(JOB, p[1])
                            and p[1].startswith(owner_prefix) for p in paths)
                    and {sha256(p[1].encode("ascii")).hexdigest() for p in paths} == set(deps.expert_batch))
        return (_single(paths, {"expertV2PrivateReviews"}) and _matches(JOB, paths[0][1])
                and paths[0][1].startswith(owner_prefix)
                and sha256(paths[0][1].encode("ascii")).hexdigest() == publication)
    if mask == EXPERT_MEDIA:
        # Full payloads may travel together only for the exact pair admitted
        # after the canonical owner proof in the active pinned read.
        if (publication is None and deps is not None and deps.owner == owner
                and type(deps.generation) is int and deps.generation > 0
                and len(deps.expert_media_pair) == 2):
            pair = deps.expert_media_pair
            return (paths == tuple(("expertV2PublicMedia", ident) for ident in pair)
                    and len(set(pair)) == 2
                    and all(_matches(HEX, ident) and ident in deps.expert_batch for ident in pair))
        return _single(paths, {"expertV2PublicMedia"}) and _matches(HEX, paths[0][1]) and paths[0][1] == publication
    return False


def _unmasked(paths, alias, owner, enrollment_uid, enrollment_generation, canonical_alias, deps):
    if owner is None:
        if _single(paths, {"creatorPortfolioAliasEnrollments", "creatorPortfolioOwnerEnrollments"}):
            col, ident = paths[0]
            if col == "creatorPortfolioAliasEnrollments":
                return ident in (alias, canonical_alias) and _matches(ALIAS, ident)
            return (enrollment_uid is not None and type(enrollment_generation) is int
                    and ident == sha256(f"pointify-creator-enrollment-v1\n{enrollment_uid}\n{enrollment_generation}".encode("ascii")).hexdigest())
        if paths == (("publicCreatorIndexBindings", alias), ("publicCreatorProfiles", alias), ("config", "community")):
            return True
        return (len(paths) == 2 and paths[0][:3] == ("publicCreatorIndexBindings", alias, "items")
                and paths[1][:3] == ("publicCreatorProfiles", alias, "items")
                and len(paths[0]) == len(paths[1]) == 4 and paths[0][3] == paths[1][3]
                and _matches(ALIAS, paths[0][3]) and deps is not None and deps.legacy_items is not None
                and paths[0][3] in deps.legacy_items)
    if deps is None or any(len(p) != 2 for p in paths):
        return False
    if any(p[0] in REPLACEMENT for p in paths):
        return len(paths) == 1 and paths[0] in deps.full
    if any(p[0] in MEDIA for p in paths):
        # Same homogeneous batches or original mixed direct singleton proof.
        if len(paths) > 8 or any(p[0] not in NATIVE for p in paths):
            return False
    if any(p[0] == "regularGalleryLegacyDerived" for p in paths):
        return len(paths) == 1 and paths[0] in deps.full
    stable = {sha256(("pointify-regular-private-slot-v1\n"+ident).encode("ascii")).hexdigest() for ident in deps.slots}
    return all(p == ("config", "community") or (p[0] != "profiles" and _owner_path(*p, owner))
               or (p[0] in {"designs", "regularGalleryHeads"} and p[1] in deps.slots)
               or (p[0] == "regularGalleryStableSlots" and p[1] in stable)
               or (p[0] in NATIVE - {"regularGalleryStableSlots"} and p in deps.full) for p in paths)


def _query(body, owner, publication, deps):
    if owner is None or set(body) != {"transaction", "structuredQuery"}:
        return False
    query = body["structuredQuery"]
    if type(query) is not dict:
        return False
    # Only a request-local, already scanned and current-generation group can
    # select the identical existing bounded trusted-job IN attribution query.
    if (publication is None and deps is not None and deps.owner == owner
            and type(deps.generation) is int and deps.generation > 0 and 2 <= len(deps.expert_batch) <= 8):
        ids = list(deps.expert_batch)
        exact_batch = {"from": [{"collectionId": "expertV2TrustedJobs"}],
                       "select": {"fields": [{"fieldPath": k} for k in ("status", "owner", "publicationId")]},
                       "where": {"fieldFilter": {"field": {"fieldPath": "publicationId"}, "op": "IN",
                                 "value": {"arrayValue": {"values": [{"stringValue": p} for p in ids]}}}},
                       "limit": 2 * len(ids)}
        if type(query.get("limit")) is int and query == exact_batch:
            return True
    try:
        value = query["where"]["fieldFilter"]["value"]["stringValue"]
    except (KeyError, TypeError):
        return False
    if not _matches(HEX, value):
        return False
    attribution = {"from": [{"collectionId": "expertV2TrustedJobs"}],
                   "select": {"fields": [{"fieldPath": k} for k in ("status", "owner", "publicationId")]},
                   "where": {"fieldFilter": {"field": {"fieldPath": "publicationId"}, "op": "EQUAL",
                                             "value": {"stringValue": value}}}, "limit": 2}
    if type(query.get("limit")) is int and query == attribution:
        return value == publication
    expected = {"from": [{"collectionId": "expertV2PublicMedia"}],
                "select": {"fields": [{"fieldPath": k} for k in EXPERT]},
                "where": {"fieldFilter": {"field": {"fieldPath": "ownerKey"}, "op": "EQUAL",
                                          "value": {"stringValue": sha256(owner.encode("ascii")).hexdigest()}}},
                "orderBy": [{"field": {"fieldPath": "__name__"}, "direction": "ASCENDING"}], "limit": 16}
    if "startAt" in query:
        try:
            after = query["startAt"]["values"][0]["referenceValue"]
        except (KeyError, IndexError, TypeError):
            return False
        p = _path(after)
        if len(p) != 2 or p[0] != "expertV2PublicMedia" or not _matches(HEX, p[1]):
            return False
        expected["startAt"] = {"values": [{"referenceValue": after}], "before": False}
    return type(query.get("limit")) is int and query == expected


def allows_creator_guest_operation(method, suffix, body, *, alias, owner, publication=None,
                                    enrollment_uid=None, enrollment_generation=None, canonical_alias=None, deps=None):
    if method != "POST" or type(body) is not dict or not _matches(ALIAS, alias) or (owner is not None and not _matches(UID, owner)):
        return False
    tx = body.get("transaction")
    if type(tx) is not str or not 1 <= len(tx) <= 2048 or not tx.isascii() or not all(c.isalnum() or c in "+/_-=" for c in tx):
        return False
    if suffix == ":runQuery":
        return _query(body, owner, publication, deps)
    if suffix != ":batchGet" or set(body) not in ({"transaction", "documents"}, {"transaction", "documents", "mask"}):
        return False
    docs = body["documents"]
    if type(docs) is not list or not 1 <= len(docs) <= 16 or not all(type(doc) is str for doc in docs) or len(set(docs)) != len(docs):
        return False
    paths = tuple(map(_path, docs))
    if not all(paths):
        return False
    if "mask" not in body:
        return _unmasked(paths, alias, owner, enrollment_uid, enrollment_generation, canonical_alias, deps)
    mask = body["mask"]
    if type(mask) is not dict or set(mask) != {"fieldPaths"} or type(mask["fieldPaths"]) is not list:
        return False
    return _masked(paths, tuple(mask["fieldPaths"]), owner, publication, enrollment_uid, deps)


REVERSE_MASK = ("schema", "bindingKey")
RECEIPT_MASK = ("schema", "operationId", "committedAt", "action", "designId")
REPLACEMENT_MASK = ("schema", "stableId", "operationId", "committedAt", "incarnation", "generation", "previousVersion")


class CreatorGuestDependencies:
    """Request-local causal admissions. No persistent cache or externally supplied IDs."""
    def __init__(self):
        self.owner = None
        self.generation = None
        self.slots = {}
        self.claims = {}
        self.witnesses = set()
        self.full = set()
        self.replacements = {}
        self.legacy_items = None
        self.legacy_alias_sources = set()
        self.expert_batch = ()
        self.expert_media_pair = ()

    @staticmethod
    def _put(table, key, value):
        from firestore_server import FirestoreError
        if key in table and table[key] != value:
            raise FirestoreError("READ_SCOPE")
        table[key] = value

    def bind_owner(self, owner, generation):
        from firestore_server import FirestoreError
        if self.owner is not None or not _matches(UID, owner) or type(generation) is not int or generation <= 0:
            raise FirestoreError("READ_SCOPE")
        self.owner, self.generation = owner, generation

    def slot(self, owner, ident, version, published):
        from firestore_server import FirestoreError, STAMP
        if owner != self.owner or not _design(ident, owner) or not _matches(STAMP, version) or not _matches(STAMP, published) or len(self.slots) >= 10 and ident not in self.slots:
            raise FirestoreError("READ_SCOPE")
        self._put(self.slots, ident, (version, published))

    def items(self, values):
        from firestore_server import FirestoreError
        if type(values) is not list or not 1 <= len(values) <= 2 or not all(_matches(ALIAS, value) for value in values) or len(set(values)) != len(values) or self.legacy_items is not None:
            raise FirestoreError("READ_SCOPE")
        self.legacy_items = frozenset(values)

    def legacy_alias_source(self, uid, ident):
        from firestore_server import FirestoreError
        if (self.legacy_items is None or not _design(ident, uid)
                or len(self.legacy_alias_sources) >= 2 and ident not in self.legacy_alias_sources):
            raise FirestoreError("READ_SCOPE")
        self.legacy_alias_sources.add(ident)

    def claim_regular(self, owner, generation, ident, source_version, published, nonce, head_version, committed, stable, binding_version):
        from firestore_server import FirestoreError, Timestamp, STAMP
        from regular_firestore_contract import resolve_regular_links
        if (owner != self.owner or generation != self.generation or not _design(ident, owner) or self.slots.get(ident) != (source_version, published)
                or not _matches(HEX, nonce) or not _matches(HEX, stable) or not _matches(STAMP, head_version)
                or not _matches(STAMP, binding_version) or type(committed) is not Timestamp or committed.value != published):
            raise FirestoreError("READ_SCOPE")
        links = resolve_regular_links(ident, generation, nonce, head_version)
        if any(key != ident and (claim[0] == nonce or claim[1] == stable) for key, claim in self.claims.items()):
            raise FirestoreError("READ_SCOPE")
        self._put(self.claims, ident, (nonce, stable, head_version, binding_version, committed, links))
        reverse = ("regularGalleryStableReverse", stable)
        receipt = ("regularGalleryOperations", nonce)
        specs = ((reverse, REVERSE_MASK), (receipt, RECEIPT_MASK))
        self.witnesses.update(specs)
        return specs

    def confirm_regular(self, ident, rows):
        from firestore_server import Document, FirestoreError
        if ident not in self.claims or type(rows) not in (list, tuple) or len(rows) != 2:
            raise FirestoreError("READ_SCOPE")
        nonce, stable, head_version, binding_version, committed, links = self.claims[ident]
        reverse, receipt = rows
        binding = sha256(("pointify-regular-private-slot-v1\n"+ident).encode("ascii")).hexdigest()
        if (type(reverse) is not Document or reverse.version != binding_version or type(reverse.fields.get("schema")) is not int
                or reverse.fields != {"schema": 1, "bindingKey": binding}
                or type(receipt) is not Document or receipt.version != head_version or type(receipt.fields.get("schema")) is not int
                or receipt.fields != {"schema": 1, "operationId": nonce, "committedAt": committed,
                                      "action": "publish", "designId": ident}):
            raise FirestoreError("READ_SCOPE")
        self.full.update((("regularGalleryStableReverse", stable), ("regularGalleryOperations", nonce),
                          links.final, links.pointer, links.png, ("regularGalleryCanonicalProfile", links.work.operation),
                          ("regularGalleryReplacementHeads", stable)))

    def claim_replacement(self, stable, work, operation, version, committed):
        from firestore_server import FirestoreError, Timestamp, STAMP
        if (("regularGalleryReplacementHeads", stable) not in self.full or not _matches(HEX, operation)
                or not _matches(STAMP, version) or type(committed) is not Timestamp
                or not any(claim[1] == stable and claim[5].work == work for claim in self.claims.values())):
            raise FirestoreError("READ_SCOPE")
        if any(key != stable and value[0] == operation for key, value in self.replacements.items()):
            raise FirestoreError("READ_SCOPE")
        self._put(self.replacements, stable, (operation, version, committed, work))
        spec = (("regularGalleryReplacementOperations", operation), REPLACEMENT_MASK)
        self.witnesses.add(spec)
        return (spec,)

    def confirm_replacement(self, stable, rows):
        from firestore_server import Document, FirestoreError, STAMP
        from regular_firestore_contract import _canonical_instant
        if stable not in self.replacements or type(rows) not in (list, tuple) or len(rows) != 1:
            raise FirestoreError("READ_SCOPE")
        operation, version, committed, work = self.replacements[stable]
        row, = rows
        if (type(row) is not Document or row.version != version or type(row.fields.get("schema")) is not int
                or type(row.fields.get("generation")) is not int or not _matches(STAMP, row.fields.get("previousVersion"))
                or _canonical_instant(row.fields["previousVersion"]) >= _canonical_instant(version)
                or row.fields != {"schema": 1, "stableId": stable, "operationId": operation, "committedAt": committed,
                                   "incarnation": work.incarnation, "generation": work.auth_generation,
                                   "previousVersion": row.fields["previousVersion"]}):
            raise FirestoreError("READ_SCOPE")
        self.full.add(("regularGalleryReplacementOperations", operation))

    def legacy(self, witness):
        from firestore_server import FirestoreError
        from firebase_library_legacy_witness import LegacyRegularWitness
        from firebase_library_legacy_assets import _path
        if (type(witness) is not LegacyRegularWitness or witness.source_id not in self.slots
                or self.slots[witness.source_id] != (witness.source_version, witness.published_at)
                or type(witness.profile) is not bytes or sha256(witness.profile).hexdigest() != witness.profile_sha256):
            raise FirestoreError("READ_SCOPE")
        self.full.add(_path(witness))


def guest_dependencies(db, tx):
    """Only the actual scoped transport (or its exact transaction-local scheduler)."""
    from firestore_server import Firestore, FirestoreError
    from regular_native_read_batch import _NativeReadBatch
    real = db.db if type(db) is _NativeReadBatch else db
    if type(real) is not Firestore or real.creator_guest_alias is None:
        return None
    if not real._creator_guest_pinned(tx) or (type(db) is _NativeReadBatch and db.tx != tx):
        raise FirestoreError("READ_SCOPE")
    return real.creator_guest_dependencies
