"""Trusted Firestore-only Expert credit projection and retirement (source-only, default-off).

Produces `communityGalleryExpertCredits/{assetId}` paired with private
`communityGalleryExpertCreditBindings/{assetId}` and private bounded per-owner index
`communityGalleryOwnerExpertCredits/{ownerKey}` ONLY from authoritative live Firestore
sources (`expertV2PublicMedia/{publicationId}`, `communityGalleryExpertAssets/{assetId}`,
`communityGalleryExpertAssetBindings/{assetId}`, and `creator_portfolio_enrollment`).

NEVER fabricates titles, creators, or user free text:
  - Creator handle comes exclusively from `resolve_existing_creator_enrollment_for_owner`
    (checking `config/community`, `communityAccountErasureAccountGenerations`, `profiles/{uid}`,
    and all 8 erasure/visibility gates inside the same transaction).
  - Title comes exclusively from either the canonical finite label `'Expert cursor'` OR an
    explicitly reviewed canonical title record bound to exact `(publicationId, sha256)` with
    unique, non-conflicting creator/title identity.
  - Default-off behind `config/community.expertCreditsProjectionEnabled` AND
    `config/community.expertCreditsReadRulesReady` (never enabled until real 10-read Rules
    consolidation is independently proven).
  - Wired directly into actual trusted producers (`publication_gateway._publish`,
    `publication_gateway._withdraw`, `vector_account_visibility._visibility_change_plan`,
    and `retire_owner_all_public_projections`) so projection, retirement, and shared
    `communityGalleryChangeSignal/latest` bumps commit in the SAME Firestore transaction.
"""
from hashlib import sha256
import re

from creator_portfolio_enrollment import (
    CreatorEnrollmentUnavailable,
    resolve_existing_creator_enrollment_for_owner,
)
from firebase_gallery_vector import Unavailable
from firestore_server import Timestamp, native_erasure_operation_path

PREFIX = "projects/pointify-community-preview/databases/(default)/documents"
CREDITS = "communityGalleryExpertCredits"
CREDIT_BINDINGS = "communityGalleryExpertCreditBindings"
OWNER_CREDITS = "communityGalleryOwnerExpertCredits"
ASSETS = "communityGalleryExpertAssets"
ASSET_BINDINGS = "communityGalleryExpertAssetBindings"
MEDIA = "expertV2PublicMedia"
SIGNAL = ("communityGalleryChangeSignal", "latest")
FEATURE = "expertCreditsProjectionEnabled"
READ_READY = "expertCreditsReadRulesReady"
CANONICAL_EXPERT_TITLE = "Expert cursor"
MAX_OWNER_CREDITS = 100
OWNER_RETIREMENT_CHUNK = 8
OWNER_RETIREMENT_PROGRESS = "communityGalleryOwnerRetirementProgress"
OWNER_RETIREMENT_ANCHOR = "communityGalleryOwnerRetirementAnchors"
LEGACY_ORIGINS = "communityGalleryExpertLegacyOrigins"

HEX64 = re.compile(r"^[a-f0-9]{64}$")
UID_RE = re.compile(r"^[A-Za-z0-9_-]{1,128}$")
HANDLE_RE = re.compile(
    r"^@(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|velvet)"
    r"_(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}$"
)
TITLE_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9 ._-]{0,59}$")
PUBLIC_KEYS = frozenset({"schema", "publicationId", "sha256", "title", "creator"})
BINDING_KEYS = frozenset({
    "schema", "id", "publicationId", "sha256", "uid", "generation",
    "title", "creator", "vectorMarker", "ownerMarker", "expertMarker",
})
TOMBSTONE_KEYS = frozenset({"schema", "id", "state"})
MAX_REVISION = 2**53 - 1


def _hex64(value):
    return type(value) is str and HEX64.fullmatch(value) is not None


def expert_credit_asset_id(publication_id, published_at):
    from firebase_gallery_projection import token
    if not _hex64(publication_id) or type(published_at) is not Timestamp:
        raise Unavailable()
    return token("expert", publication_id, published_at.value)


def _write(db, path, old, data):
    if old is not None and old.fields == data:
        return []
    return [db.write(path, data, exists=False)] if old is None else [db.write(path, data, version=old.version)]


def _bump_signal(db, tx, *, create_if_absent=True):
    (signal,) = db.read(tx, SIGNAL, require_complete=True)
    if signal is None:
        if not create_if_absent:
            return []
        return [db.write(SIGNAL, {"schema": 1, "revision": 1}, exists=False)]
    f = signal.fields
    rev = f.get("revision")
    if (
        set(f) != {"schema", "revision"}
        or type(f.get("schema")) is not int
        or f["schema"] != 1
        or type(rev) is not int
        or not 1 <= rev < MAX_REVISION
    ):
        raise Unavailable()
    return [db.write(SIGNAL, {"schema": 1, "revision": rev + 1}, version=signal.version)]


def _owner_credit_ids(row):
    if row is None:
        return []
    f = row.fields
    ids = f.get("ids")
    if (
        set(f) != {"schema", "ids"}
        or type(f.get("schema")) is not int
        or f["schema"] != 1
        or type(ids) is not list
        or len(ids) > MAX_OWNER_CREDITS
        or any(not _hex64(x) for x in ids)
        or ids != sorted(set(ids))
    ):
        raise Unavailable()
    return list(ids)


def _owner_credit_write(db, owner_key, old_row, new_ids):
    ordered = sorted(set(new_ids))
    if len(ordered) > MAX_OWNER_CREDITS:
        raise Unavailable()
    if old_row is None and not ordered:
        return []
    return _write(db, (OWNER_CREDITS, owner_key), old_row, {"schema": 1, "ids": ordered})


def _validate_prior(credit_row, binding_row, asset_id):
    if credit_row is None and binding_row is None:
        return None
    if credit_row is None or binding_row is None or credit_row.version != binding_row.version:
        raise Unavailable()
    cf, bf = credit_row.fields, binding_row.fields
    if type(cf.get("schema")) is not int or cf["schema"] != 1 or type(bf.get("schema")) is not int or bf["schema"] != 1:
        raise Unavailable()
    if set(cf) == TOMBSTONE_KEYS:
        if cf != {"schema": 1, "id": asset_id, "state": "retired"} or bf != cf:
            raise Unavailable()
        return "retired"
    if set(cf) != PUBLIC_KEYS or set(bf) != BINDING_KEYS or bf.get("id") != asset_id:
        raise Unavailable()
    if any(cf.get(k) != bf.get(k) for k in ("publicationId", "sha256", "title", "creator")):
        raise Unavailable()
    return "current"


def _verified_title(reviewed_title_doc, publication_id, digest):
    if reviewed_title_doc is None:
        return CANONICAL_EXPERT_TITLE
    f = reviewed_title_doc.fields
    title = f.get("title")
    if (
        set(f) != {"schema", "publicationId", "sha256", "title"}
        or type(f.get("schema")) is not int
        or f["schema"] != 1
        or f.get("publicationId") != publication_id
        or f.get("sha256") != digest
        or type(title) is not str
        or title != title.strip()
        or TITLE_RE.fullmatch(title) is None
    ):
        raise Unavailable()
    return title


def _config_enabled(config):
    return config is not None and all(
        config.fields.get(k) is True
        for k in ("enabled", "publicReadEnabled", "writesEnabled", FEATURE, READ_READY)
    )


def _observe_expert_asset_authority(db, tx, asset_id, *, reviewed_title_doc=None):
    """Verify exact live Expert asset + private binding + canonical media + enrolled creator + 8 gates."""
    asset_row, binding_row = db.read(tx, (ASSETS, asset_id), (ASSET_BINDINGS, asset_id), require_complete=True)
    if asset_row is None or binding_row is None:
        return None
    af, bf = asset_row.fields, binding_row.fields
    if (
        type(af.get("schema")) is not int
        or af["schema"] != 1
        or type(bf.get("schema")) is not int
        or bf["schema"] != 1
        or bf.get("guestAssetReadEnabled") is not True
    ):
        return None
    pub_id = af.get("publicationId")
    digest = af.get("sha256")
    uid = bf.get("ownerUid")
    generation = bf.get("generation")
    published_at = bf.get("publishedAt")
    if (
        not _hex64(pub_id)
        or not _hex64(digest)
        or bf.get("sourceId") != pub_id
        or type(uid) is not str
        or UID_RE.fullmatch(uid) is None
        or type(generation) is not int
        or generation <= 0
        or type(published_at) is not Timestamp
    ):
        return None
    owner_key = sha256(uid.encode("ascii")).hexdigest()
    erasure_col, erasure_key = native_erasure_operation_path(uid)
    (media_row, vec_m, own_m, exp_m, *erasure_rows) = db.read(
        tx,
        (MEDIA, pub_id),
        ("communityVectorAccountVisibility", uid),
        ("communityVectorOwnerVisibility", uid),
        ("communityAccountVisibility", owner_key),
        (erasure_col, erasure_key),
        (erasure_col, erasure_key.upper()),
        ("communityAccountErasureOwnerFences", erasure_key),
        ("communityAccountErasureOwnerFences", erasure_key.upper()),
        require_complete=True,
    )
    if media_row is None or any(r is not None for r in erasure_rows):
        return None
    if any(m is not None and m.fields.get("state") != "visible" for m in (vec_m, own_m, exp_m)):
        return None
    mf = media_row.fields
    if (
        mf.get("status") != "published"
        or mf.get("ownerKey") != owner_key
        or mf.get("publicationVisibility", "visible") != "visible"
        or mf.get("publishedAt") != published_at
        or mf.get("sha256") != digest
        or mf.get("mime") != "image/png"
    ):
        return None
    try:
        scope = resolve_existing_creator_enrollment_for_owner(db, tx, uid)
    except CreatorEnrollmentUnavailable:
        return None
    if scope.uid != uid or scope.generation != generation or HANDLE_RE.fullmatch(scope.public_name) is None:
        return None
    title = _verified_title(reviewed_title_doc, pub_id, digest)
    public_credit = {
        "schema": 1,
        "publicationId": pub_id,
        "sha256": digest,
        "title": title,
        "creator": scope.public_name,
    }
    private_binding = {
        "schema": 1,
        "id": asset_id,
        "publicationId": pub_id,
        "sha256": digest,
        "uid": uid,
        "generation": generation,
        "title": title,
        "creator": scope.public_name,
        "vectorMarker": vec_m is not None,
        "ownerMarker": own_m is not None,
        "expertMarker": exp_m is not None,
    }
    return public_credit, private_binding, owner_key


def prepare_expert_credit_from_publish(
    db, tx, *, uid, owner_key, publication_id, digest, reviewed_title_doc=None, bump_signal=True, creator_scope=None
):
    """Retired credit-only preparation; flags off remain compatible.

    When enabled, refuse: only the postcommit native intent can prove the exact
    timestamp-derived asset and atomically publish its bound credit.
    """
    if (
        getattr(db, "prefix", None) != PREFIX
        or type(uid) is not str
        or UID_RE.fullmatch(uid) is None
        or not _hex64(owner_key)
        or sha256(uid.encode("ascii")).hexdigest() != owner_key
        or not _hex64(publication_id)
        or not _hex64(digest)
    ):
        raise Unavailable()
    (config,) = db.read(tx, ("config", "community"), require_complete=True)
    if not _config_enabled(config):
        return []
    # Firestore REQUEST_TIME is unknown until native commit; no credit without exact asset.
    raise Unavailable()


def _exact_credit_owner(db, tx, binding, owner_key, *, publication_id=None):
    """Prove the canonical timestamp-derived opaque asset from its private binding.

    Withdrawal can remove media timestamp/bytes: the paired exact historical
    asset and private asset binding remain the identity authority. Never guess
    an alternate ID from publicationId alone, and never trust owner-index alone.
    """
    from firebase_gallery_projection import token
    uid, pub = binding.get("uid"), binding.get("publicationId")
    generation, opaque = binding.get("generation"), binding.get("id")
    if (type(uid) is not str or UID_RE.fullmatch(uid) is None
            or sha256(uid.encode("ascii")).hexdigest() != owner_key
            or not _hex64(pub) or (publication_id is not None and pub != publication_id)
            or not _hex64(binding.get("sha256")) or not _hex64(opaque)
            or type(generation) is not int or generation <= 0):
        raise Unavailable()
    gen, media, asset, asset_binding = db.read(
        tx, ("communityAccountErasureAccountGenerations", uid), (MEDIA, pub),
        (ASSETS, opaque), (ASSET_BINDINGS, opaque), require_complete=True,
    )
    if gen is None or gen.fields.get("createdAtMs") != generation or asset is None or asset_binding is None:
        raise Unavailable()
    a, b = asset.fields, asset_binding.fields
    stamp = b.get("publishedAt")
    if (a.get("schema") != 1 or a.get("publicationId") != pub or a.get("mime") != "image/png"
            or a.get("sha256") != binding["sha256"] or type(a.get("payload")) is not bytes
            or not 1 <= len(a["payload"]) <= 256 * 1024
            or sha256(a["payload"]).hexdigest() != binding["sha256"]
            or asset.version != asset_binding.version or b.get("schema") != 1
            or b.get("ownerUid") != uid or b.get("generation") != generation
            or b.get("sourceId") != pub or type(stamp) is not Timestamp
            or token("expert",pub,stamp.value) != opaque):
        raise Unavailable()
    if media is not None:
        if (media.fields.get("ownerKey") != owner_key
                or media.fields.get("status") not in ("published", "withdrawn")
                or (media.fields.get("status") == "published"
                    and (media.fields.get("sha256") != binding["sha256"]
                         or media.fields.get("publishedAt") != stamp))):
            raise Unavailable()
    return uid, generation, media


def _terminal_credit_revocation(db, tx, binding, *, owner_key=None):
    from regular_firebase_direct import exact_owner_erasure_consent
    uid = binding.get("uid")
    if type(uid) is not str or UID_RE.fullmatch(uid) is None:
        raise Unavailable()
    actual_key = sha256(uid.encode("ascii")).hexdigest()
    if owner_key is not None and actual_key != owner_key:
        raise Unavailable()
    uid, generation, media = _exact_credit_owner(db, tx, binding, actual_key)
    return ((media is not None and media.fields.get("status") == "withdrawn")
            or exact_owner_erasure_consent(db,tx,uid,generation))


def _legacy_origin(opaque, owner, pub, digest, generation, asset_version, binding_version, media_version):
    if (any(not _hex64(x) for x in (opaque, owner, pub, digest))
            or type(generation) is not int or generation <= 0
            or any(type(x) is not str or not x or len(x) > 40 for x in (asset_version, binding_version, media_version))):
        raise Unavailable()
    return {"schema": 1, "id": opaque, "ownerKey": owner, "publicationId": pub, "sha256": digest,
            "generation": generation, "assetVersion": asset_version, "bindingVersion": binding_version,
            "mediaVersion": media_version}


def _exact_legacy_collection(db, tx, collection, ids):
    expected = {db.path((collection, x)) for x in ids}
    rows = db.request("POST", ":runQuery", {"transaction": tx, "structuredQuery": {
        "from": [{"collectionId": collection}], "select": {"fields": [{"fieldPath": "__name__"}]},
        "limit": len(ids) + 1}})
    if type(rows) is not list:
        raise Unavailable()
    if not ids:
        if (len(rows) != 1 or type(rows[0]) is not dict or not rows[0].get("readTime")
                or not set(rows[0]).issubset({"readTime", "done"})
                or ("done" in rows[0] and rows[0]["done"] is not True)):
            raise Unavailable()
        return
    found = []
    for row in rows:
        if (type(row) is not dict or not row.get("readTime") or type(row.get("document")) is not dict):
            raise Unavailable()
        found.append(row["document"].get("name"))
    if len(found) != len(ids) or set(found) != expected:
        raise Unavailable()


def prepare_legacy_expert_origins(db, tx, *, expected_revision, expected_manifest, enabled=False):
    """One exact reviewed three-image migration; no general legacy adoption or activation."""
    from firebase_expert_image_pages import CURRENT, PAGES, RECEIPTS, _proven_asset
    from expert_image_postcommit import INTENTS, OWNER_PENDING
    if (enabled is not True or getattr(db, "prefix", None) != PREFIX or type(tx) is not str or not tx
            or not _hex64(expected_revision) or type(expected_manifest) is not list or len(expected_manifest) != 3):
        raise Unavailable()
    keys = {"id", "publicationId", "sha256", "assetVersion", "bindingVersion", "mediaVersion"}
    if any(type(x) is not dict or set(x) != keys or any(not _hex64(x[k]) for k in ("id", "publicationId", "sha256"))
           or any(type(x[k]) is not str or not x[k] or len(x[k]) > 40 for k in ("assetVersion", "bindingVersion", "mediaVersion"))
           for x in expected_manifest):
        raise Unavailable()
    ids = [x["id"] for x in expected_manifest]
    if len(set(ids)) != 3 or len({x["publicationId"] for x in expected_manifest}) != 3:
        raise Unavailable()
    config, root, page, receipt = db.read(tx, ("config", "community"), CURRENT, (PAGES, "latest"), (RECEIPTS, "latest"), require_complete=True)
    expected_page = {"schema": 1, "ids": ids, "next": None}
    if (config is None or any(config.fields.get(k) is not True for k in ("enabled", "publicReadEnabled", "writesEnabled"))
            or config.fields.get(FEATURE) is True or config.fields.get(READ_READY) is True
            or root is None or root.fields.get("enabled") is not True or root.fields.get("expertImagePageRevision") != expected_revision
            or page is None or page.fields != expected_page
            or receipt is None or receipt.fields != {"revision": expected_revision, "page": expected_page}):
        raise Unavailable()
    for collection, expected in ((PAGES, ["latest"]), (RECEIPTS, ["latest"]), (ASSETS, ids), (ASSET_BINDINGS, ids),
            (CREDITS, []), (CREDIT_BINDINGS, []), (OWNER_CREDITS, []), (INTENTS, []), (OWNER_PENDING, []), (LEGACY_ORIGINS, [])):
        _exact_legacy_collection(db, tx, collection, expected)
    writes = []
    group = {}
    for item in expected_manifest:
        opaque, pub, digest = item["id"], item["publicationId"], item["sha256"]
        a, b, m, origin, intent, old_credit, old_binding = db.read(tx, (ASSETS, opaque), (ASSET_BINDINGS, opaque), (MEDIA, pub),
            (LEGACY_ORIGINS, opaque), (INTENTS, pub), (CREDITS, opaque), (CREDIT_BINDINGS, opaque), require_complete=True)
        if (a is None or b is None or m is None or any(x is not None for x in (origin, intent, old_credit, old_binding))
                or (a.version, b.version, m.version) != (item["assetVersion"], item["bindingVersion"], item["mediaVersion"])):
            raise Unavailable()
        actual, asset, binding, _ignored = _proven_asset(db, tx, pub, digest)
        visa = b.fields.get("visibility")
        if (actual != opaque or a.fields != asset or b.fields != binding | {"visibility": visa}
                or visa != binding["visibility"]):
            raise Unavailable()
        auth = _observe_expert_asset_authority(db, tx, opaque)
        if auth is None:
            raise Unavailable()
        public, private, owner = auth
        uid, generation, current_media = _exact_credit_owner(db, tx, private, owner, publication_id=pub)
        if (current_media is None or current_media.version != m.version or public["sha256"] != digest
                or uid != binding["ownerUid"] or generation != binding["generation"]):
            raise Unavailable()
        if owner not in group:
            (index,) = db.read(tx, (OWNER_CREDITS, owner), require_complete=True)
            if index is not None:
                raise Unavailable()
            group[owner] = []
        group[owner].append(opaque)
        writes.extend([db.write((CREDITS, opaque), public, exists=False),
            db.write((CREDIT_BINDINGS, opaque), private, exists=False),
            db.write((LEGACY_ORIGINS, opaque), _legacy_origin(opaque, owner, pub, digest, generation,
                a.version, b.version, m.version), exists=False)])
    for owner, tracked in group.items():
        writes.extend(_owner_credit_write(db, owner, None, tracked))
    writes.extend(_bump_signal(db, tx))
    return len(expected_manifest), writes


def _terminal_image_plan(db, tx, retired):
    """Remove exact native producer assets and active page membership together.

    Legacy credit-only rows without an intent keep the prior retirement contract.
    A native accepted or pending intent is never adopted or repaired here.
    """
    from firebase_expert_image_pages import CURRENT, PAGES, RECEIPTS, _ordered_pages, plan_pages, prepare_page_transition
    from expert_image_postcommit import INTENTS, OWNER_PENDING, _receipt, _pending_ids, _pending_write
    targets, writes, pending, legacy = set(), [], set(), set()
    pending_by_owner = {}
    for opaque, owner, pub, digest, generation, credit_row, credit_binding in retired:
        intent, origin = db.read(tx, (INTENTS, pub), (LEGACY_ORIGINS, opaque), require_complete=True)
        if origin is not None:
            if intent is not None or credit_row is None or credit_binding is None:
                raise Unavailable()
            a, b = db.read(tx, (ASSETS, opaque), (ASSET_BINDINGS, opaque), require_complete=True)
            if (a is None or b is None or origin.fields != _legacy_origin(opaque, owner, pub, digest, generation,
                        a.version, b.version, origin.fields.get("mediaVersion"))
                    or len({origin.version, credit_row.version, credit_binding.version}) != 1):
                raise Unavailable()
            _exact_credit_owner(db, tx, credit_binding.fields, owner, publication_id=pub)
            tomb = {"schema": 1, "id": opaque, "state": "retired"}
            writes.extend(_write(db, (ASSETS, opaque), a, tomb))
            writes.extend(_write(db, (ASSET_BINDINGS, opaque), b, tomb))
            writes.extend(_write(db, (LEGACY_ORIGINS, opaque), origin, tomb))
            targets.add(opaque)
            continue
        if intent is None:
            if credit_row is not None:
                # Credit-only legacy is permitted only if the active image index
                # positively does not include this ID. A missing native receipt
                # for an indexed asset is corruption, not an invitation to adopt.
                legacy.add(opaque)
            continue
        state = intent.fields.get("state")
        if state not in ("pending", "accepted") or intent.fields != _receipt(owner, pub, digest, generation, state):
            raise Unavailable()
        a, b = db.read(tx, (ASSETS, opaque), (ASSET_BINDINGS, opaque), require_complete=True)
        if state == "accepted":
            if (credit_row is None or credit_binding is None or a is None or b is None
                    or len({credit_row.version, credit_binding.version, a.version, b.version, intent.version}) != 1):
                raise Unavailable()
            # Caller already proved canonical token, tied owner, generation and exact digest.
            writes.extend(_write(db, (ASSETS, opaque), a, {"schema": 1, "id": opaque, "state": "retired"}))
            writes.extend(_write(db, (ASSET_BINDINGS, opaque), b, {"schema": 1, "id": opaque, "state": "retired"}))
            targets.add(opaque)
        else:
            actual_credit, actual_binding = db.read(tx, (CREDITS, opaque), (CREDIT_BINDINGS, opaque), require_complete=True)
            if any(row is not None for row in (a, b, credit_row, credit_binding, actual_credit, actual_binding)):
                raise Unavailable()
            if owner not in pending_by_owner:
                (idx,) = db.read(tx, (OWNER_PENDING, owner), require_complete=True)
                if idx is None:
                    raise Unavailable()
                pending_by_owner[owner] = (idx, _pending_ids(idx))
            idx, remaining = pending_by_owner[owner]
            if pub not in remaining:
                raise Unavailable()
            remaining.remove(pub)
            pending.add(opaque)
        # Minimal tombstone makes post-commit replay impossible without retaining identity fields.
        writes.extend(_write(db, (INTENTS, pub), intent, {"schema": 1, "state": "retired"}))
    for owner, (idx, remaining) in pending_by_owner.items():
        writes.extend(_pending_write(db, owner, idx, remaining))
    if not (targets or pending or legacy):
        return writes
    (root,) = db.read(tx, CURRENT, require_complete=True)
    if root is None and not (targets or pending):
        return writes  # Historical credit-only installation, no native image index.
    if root is None or not _hex64(root.fields.get("expertImagePageRevision")):
        raise Unavailable()
    revision = root.fields["expertImagePageRevision"]
    try:
        ids = _ordered_pages(db, tx, revision)
        old_revision, old_pages = plan_pages(ids)
        if (old_revision != revision or not targets.issubset(ids)
                or (pending | legacy).intersection(ids)):
            raise Unavailable()
        if not targets:
            return writes
        new_revision, page_writes = prepare_page_transition(db, tx, ids, [x for x in ids if x not in targets])
        writes.extend(page_writes)
        change = db.write(CURRENT, {"expertImagePageRevision": new_revision}, version=root.version)
        change["updateMask"] = {"fieldPaths": ["expertImagePageRevision"]}
        writes.append(change)
    except Exception as e:
        raise Unavailable() from e
    return writes


def _retirement_tuple(opaque, owner, credit_row, credit_binding):
    f = credit_binding.fields
    return opaque, owner, f["publicationId"], f["sha256"], f["generation"], credit_row, credit_binding


def prepare_expert_credit_retirement_for_publication(
    db, tx, *, owner_key, publication_id, bump_signal=True, owner_uid=None
):
    """Atomically retire any active Expert credit for publication_id inside _withdraw.

    Executes even when new admission flags are OFF so withdrawal ALWAYS revokes public credits.
    """
    if getattr(db, "prefix", None) != PREFIX or not _hex64(owner_key) or not _hex64(publication_id):
        raise Unavailable()
    from firebase_gallery_projection import token
    owner_index, media = db.read(tx, (OWNER_CREDITS, owner_key), (MEDIA, publication_id), require_complete=True)
    tracked_ids = _owner_credit_ids(owner_index)
    if media is None or media.fields.get("ownerKey") != owner_key:
        raise Unavailable()
    stamp = media.fields.get("publishedAt")
    canonical_id = token("expert",publication_id,stamp.value) if type(stamp) is Timestamp else None
    candidates = sorted(set(tracked_ids) | ({canonical_id} if canonical_id is not None else set()))
    if not candidates:
        return []
    read_paths = []
    for cid in candidates:
        read_paths.extend(((CREDITS, cid), (CREDIT_BINDINGS, cid)))
    fetched = db.read(tx, *read_paths, require_complete=True)
    writes = []
    removed = set()
    terminal_images = []
    for idx, cid in enumerate(candidates):
        c_row, b_row = fetched[2 * idx : 2 * idx + 2]
        prior = _validate_prior(c_row, b_row, cid)
        if prior == "current":
            _exact_credit_owner(db, tx, b_row.fields, owner_key)
        if prior == "current" and c_row.fields.get("publicationId") == publication_id:
            _exact_credit_owner(db, tx, b_row.fields, owner_key, publication_id=publication_id)
            tomb = {"schema": 1, "id": cid, "state": "retired"}
            writes.extend(_write(db, (CREDITS, cid), c_row, tomb))
            writes.extend(_write(db, (CREDIT_BINDINGS, cid), b_row, tomb))
            removed.add(cid)
            terminal_images.append(_retirement_tuple(cid, owner_key, c_row, b_row))
        elif prior == "retired" and cid in tracked_ids and cid == canonical_id:
            removed.add(cid)
    if canonical_id is not None and canonical_id not in removed:
        from expert_image_postcommit import INTENTS
        (intent,) = db.read(tx, (INTENTS, publication_id), require_complete=True)
        if intent is not None:
            if (owner_uid is None or not UID_RE.fullmatch(owner_uid)
                    or sha256(owner_uid.encode("ascii")).hexdigest() != owner_key
                    or intent.fields.get("state") != "pending"
                    or not _hex64(media.fields.get("sha256")) or canonical_id in tracked_ids):
                raise Unavailable()
            (gen,) = db.read(tx, ("communityAccountErasureAccountGenerations", owner_uid), require_complete=True)
            generation = intent.fields.get("generation")
            if gen is None or gen.fields.get("createdAtMs") != generation:
                raise Unavailable()
            terminal_images.append((canonical_id, owner_key, publication_id, media.fields["sha256"], generation, None, None))
    writes.extend(_terminal_image_plan(db, tx, terminal_images))
    if removed:
        remaining = [x for x in tracked_ids if x not in removed]
        writes.extend(_owner_credit_write(db, owner_key, owner_index, remaining))
        if bump_signal:
            writes.extend(_bump_signal(db, tx))
    return writes


def prepare_owner_expert_credit_retirements(db, tx, owner_key, *, expected_ids=None, generation=None):
    """Prepare one bounded chunk; all listed credit pairs must be current and same-owner.

    The caller validates the erasure receipt and persists exact remaining IDs in
    the same transaction. Missing or retired listed pairs are corruption.
    """
    if getattr(db, "prefix", None) != PREFIX or not _hex64(owner_key):
        raise Unavailable()
    (owner_index,) = db.read(tx, (OWNER_CREDITS, owner_key), require_complete=True)
    tracked_ids = _owner_credit_ids(owner_index)
    if expected_ids is not None and tracked_ids != expected_ids:
        raise Unavailable()
    if not tracked_ids:
        return [], 0
    # Validate complete credit/owner metadata (no image payload) in bounded reads,
    # before selecting any chunk, so corrupt foreign/missing entries never clear.
    pairs = []
    for offset in range(0, len(tracked_ids), OWNER_RETIREMENT_CHUNK):
        batch = tracked_ids[offset:offset + OWNER_RETIREMENT_CHUNK]
        paths = [path for cid in batch for path in ((CREDITS, cid), (CREDIT_BINDINGS, cid))]
        fetched = db.read(tx, *paths, require_complete=True)
        if len(fetched) != len(paths):
            raise Unavailable()
        for i, cid in enumerate(batch):
            c_row, b_row = fetched[2*i:2*i+2]
            if _validate_prior(c_row, b_row, cid) != "current":
                raise Unavailable()
            f = b_row.fields
            uid = f.get("uid")
            if (type(uid) is not str or not UID_RE.fullmatch(uid)
                    or sha256(uid.encode("ascii")).hexdigest() != owner_key
                    or type(f.get("generation")) is not int or f["generation"] <= 0
                    or (generation is not None and f["generation"] != generation)
                    or not _hex64(f.get("publicationId")) or not _hex64(f.get("sha256"))):
                raise Unavailable()
            pairs.append((cid,c_row,b_row))
    writes, terminal_images = [], []
    selected = pairs[:OWNER_RETIREMENT_CHUNK]
    for cid,c_row,b_row in selected:
        if not _terminal_credit_revocation(db, tx, b_row.fields, owner_key=owner_key):
            raise Unavailable()
        tomb = {"schema": 1, "id": cid, "state": "retired"}
        writes.extend(_write(db, (CREDITS, cid), c_row, tomb))
        writes.extend(_write(db, (CREDIT_BINDINGS, cid), b_row, tomb))
        terminal_images.append(_retirement_tuple(cid, owner_key, c_row, b_row))
    writes.extend(_terminal_image_plan(db, tx, terminal_images))
    writes.extend(_owner_credit_write(db, owner_key, owner_index, tracked_ids[len(selected):]))
    return writes, len(selected)


def prepare_owner_pending_intent_retirements(db, tx, uid, owner_key, generation, expected_ids):
    from expert_image_postcommit import INTENTS, OWNER_PENDING, _receipt, _pending_ids
    from regular_firebase_direct import exact_owner_erasure_consent
    if (getattr(db, "prefix", None) != PREFIX or type(uid) is not str or UID_RE.fullmatch(uid) is None
            or sha256(uid.encode("ascii")).hexdigest() != owner_key
            or not exact_owner_erasure_consent(db, tx, uid, generation)):
        raise Unavailable()
    (row,) = db.read(tx, (OWNER_PENDING, owner_key), require_complete=True)
    if _pending_ids(row) != expected_ids:
        raise Unavailable()
    proofs = []
    for offset in range(0, len(expected_ids), OWNER_RETIREMENT_CHUNK):
        batch = expected_ids[offset:offset + OWNER_RETIREMENT_CHUNK]
        intents = db.read(tx, *((INTENTS, pub) for pub in batch), require_complete=True)
        media_rows = db.read(tx, *((MEDIA, pub) for pub in batch),
                             mask=("ownerKey", "status", "sha256", "publishedAt"), require_complete=True)
        if len(intents) != len(batch) or len(media_rows) != len(batch):
            raise Unavailable()
        for pub, intent, media in zip(batch, intents, media_rows, strict=True):
            fields = media.fields if media is not None else {}
            digest, stamp = fields.get("sha256"), fields.get("publishedAt")
            if (intent is None or not _hex64(digest) or type(stamp) is not Timestamp
                    or fields.get("ownerKey") != owner_key or fields.get("status") != "published"
                    or intent.fields != _receipt(owner_key, pub, digest, generation, "pending")):
                raise Unavailable()
            opaque = expert_credit_asset_id(pub, stamp)
            proofs.append((opaque, owner_key, pub, digest, generation, None, None))
    selected = proofs[:OWNER_RETIREMENT_CHUNK]
    return _terminal_image_plan(db, tx, selected), len(selected)


def _progress_identity(owner_key, generation, operation):
    from firestore_server import Timestamp
    receipt = operation.get("clientReceipt")
    requested = operation.get("requestedAt")
    if (not _hex64(owner_key) or type(generation) is not int or generation <= 0
            or not _hex64(receipt) or type(requested) is not Timestamp):
        raise Unavailable()
    key = sha256(f"pointify-gallery-owner-retirement-v1\n{owner_key}\n{generation}\n{receipt}".encode("ascii")).hexdigest()
    return (OWNER_RETIREMENT_PROGRESS,key), {
        "schema":1,"ownerKey":owner_key,"generation":generation,
        "clientReceiptSha256":sha256(receipt.encode("ascii")).hexdigest(),"requestedAt":requested,
    }


def _suffix_hash(ids):
    return sha256(("pointify-gallery-retirement-suffix-v1\n"+"\n".join(ids)).encode("ascii")).hexdigest()


def _anchor_path(owner_key, generation):
    key=sha256(f"pointify-gallery-owner-retirement-anchor-v1\n{owner_key}\n{generation}".encode("ascii")).hexdigest()
    return OWNER_RETIREMENT_ANCHOR,key


def _progress_prior(anchor, progress, identity, tracked, *, allow_create):
    # The separate create-once generation anchor pins the only acceptable
    # operation and all possible remaining inventory suffixes, without retaining
    # actual retired IDs. Missing either side after first commit fails closed.
    if anchor is None and progress is None:
        if allow_create is not True:
            raise Unavailable()
        total=len(tracked)
        anchor_fields=identity | {"total":total,"suffixHashes":[_suffix_hash(tracked[i:]) for i in range(total+1)]}
        return total,0,anchor_fields
    if anchor is None or progress is None:
        raise Unavailable()
    a=anchor.fields
    total,hashes=a.get("total"),a.get("suffixHashes")
    if (type(total) is not int or not 0 <= total <= MAX_OWNER_CREDITS
            or type(hashes) is not list or len(hashes)!=total+1
            or any(not _hex64(x) for x in hashes)
            or hashes[-1] != _suffix_hash([])
            or a != identity | {"total":total,"suffixHashes":hashes}):
        raise Unavailable()
    f=progress.fields
    done,remaining=f.get("retired"),f.get("remaining")
    if (type(done) is not int or not 0 <= done <= total
            or (done!=total and done % OWNER_RETIREMENT_CHUNK != 0)
            or remaining != tracked or total-done != len(tracked)
            or hashes[done] != _suffix_hash(tracked)
            or f != identity | {"total":total,"retired":done,"remaining":remaining,
                                "state":"complete" if not tracked else "pending"}):
        raise Unavailable()
    return total,done,None


def prepare_expert_credit_projection(db, tx, asset_id, *, reviewed_title_doc=None, bump_signal=True):
    """Prepare atomic credit + binding + owner-index + signal writes (or retirement tombstones) in one tx."""
    if getattr(db, "prefix", None) != PREFIX or not _hex64(asset_id):
        raise Unavailable()
    (config,) = db.read(tx, ("config", "community"), require_complete=True)
    credit_path, bind_path = (CREDITS, asset_id), (CREDIT_BINDINGS, asset_id)
    old_credit, old_binding = db.read(tx, credit_path, bind_path, require_complete=True)
    prior_state = _validate_prior(old_credit, old_binding, asset_id)

    config_enabled = _config_enabled(config)
    authoritative = _observe_expert_asset_authority(db, tx, asset_id, reviewed_title_doc=reviewed_title_doc)

    # Gates such as account hide and global config off are reversible: retain identities.
    # Only a proven terminal withdrawal or erasure operation can destroy a credit.
    if authoritative is None or not config_enabled:
        if prior_state is None or prior_state == "retired":
            return []
        if not _terminal_credit_revocation(db, tx, old_binding.fields):
            return []
        tombstone = {"schema": 1, "id": asset_id, "state": "retired"}
        writes = _write(db, credit_path, old_credit, tombstone) + _write(db, bind_path, old_binding, tombstone)
        prior_uid = old_binding.fields.get("uid")
        if type(prior_uid) is str and UID_RE.fullmatch(prior_uid):
            owner_key = sha256(prior_uid.encode("ascii")).hexdigest()
            (owner_index,) = db.read(tx, (OWNER_CREDITS, owner_key), require_complete=True)
            tracked = _owner_credit_ids(owner_index)
            if asset_id in tracked:
                writes.extend(_owner_credit_write(db, owner_key, owner_index, [x for x in tracked if x != asset_id]))
        writes.extend(_terminal_image_plan(db, tx, [_retirement_tuple(asset_id, owner_key, old_credit, old_binding)]))
        if bump_signal:
            writes.extend(_bump_signal(db, tx))
        return writes

    if prior_state == "retired":
        raise Unavailable()
    public_credit, private_binding, owner_key = authoritative
    (owner_index,) = db.read(tx, (OWNER_CREDITS, owner_key), require_complete=True)
    tracked = _owner_credit_ids(owner_index)
    # Reject conflicting creator/title mutation on an existing active credit without explicit retirement.
    if prior_state == "current" and (
        old_credit.fields["creator"] != public_credit["creator"]
        or old_credit.fields["publicationId"] != public_credit["publicationId"]
        or old_credit.fields["sha256"] != public_credit["sha256"]
    ):
        raise Unavailable()
    if (
        old_credit is not None
        and old_credit.fields == public_credit
        and old_binding.fields == private_binding
        and asset_id in tracked
    ):
        return []
    # Active image credits belong exclusively to canonical producer/migration.
    from firebase_expert_image_pages import CURRENT, _ordered_pages
    (root,) = db.read(tx, CURRENT, require_complete=True)
    if root is not None:
        revision = root.fields.get("expertImagePageRevision")
        if not _hex64(revision) or asset_id in _ordered_pages(db, tx, revision):
            raise Unavailable()
    writes = (
        [db.write(credit_path, public_credit, exists=False), db.write(bind_path, private_binding, exists=False)]
        if old_credit is None
        else [
            db.write(credit_path, public_credit, version=old_credit.version),
            db.write(bind_path, private_binding, version=old_binding.version),
        ]
    )
    writes.extend(_owner_credit_write(db, owner_key, owner_index, tracked + [asset_id]))
    if bump_signal:
        writes.extend(_bump_signal(db, tx))
    return writes


def project_expert_credit(db, asset_id, *, enabled=False, reviewed_title_doc=None):
    """Transactionally project or retire a verified Expert credit; default-off."""
    if enabled is not True or getattr(db, "prefix", None) != PREFIX or not _hex64(asset_id):
        return "pending"

    def apply(tx):
        writes = prepare_expert_credit_projection(db, tx, asset_id, reviewed_title_doc=reviewed_title_doc)
        return (
            "accepted" if writes or db.read(tx, (CREDITS, asset_id), require_complete=True)[0] is not None else "pending"
        ), writes

    try:
        return db.transact(apply)
    except Exception:
        return "pending"


def retire_expert_credit(db, asset_id, *, enabled=False):
    """Force atomic retirement of an Expert credit once source/gate/config revokes authority."""
    if enabled is not True or getattr(db, "prefix", None) != PREFIX or not _hex64(asset_id):
        return "pending"

    def apply(tx):
        credit_path, bind_path = (CREDITS, asset_id), (CREDIT_BINDINGS, asset_id)
        old_credit, old_binding = db.read(tx, credit_path, bind_path, require_complete=True)
        prior_state = _validate_prior(old_credit, old_binding, asset_id)
        if prior_state is None or prior_state == "retired":
            return "accepted", []
        if not _terminal_credit_revocation(db, tx, old_binding.fields):
            return "pending", []
        tombstone = {"schema": 1, "id": asset_id, "state": "retired"}
        writes = _write(db, credit_path, old_credit, tombstone) + _write(db, bind_path, old_binding, tombstone)
        prior_uid = old_binding.fields.get("uid")
        if type(prior_uid) is str and UID_RE.fullmatch(prior_uid):
            owner_key = sha256(prior_uid.encode("ascii")).hexdigest()
            (owner_index,) = db.read(tx, (OWNER_CREDITS, owner_key), require_complete=True)
            tracked = _owner_credit_ids(owner_index)
            if asset_id in tracked:
                writes.extend(_owner_credit_write(db, owner_key, owner_index, [x for x in tracked if x != asset_id]))
        writes.extend(_terminal_image_plan(db, tx, [_retirement_tuple(asset_id, owner_key, old_credit, old_binding)]))
        writes.extend(_bump_signal(db, tx))
        return "accepted", writes

    try:
        return db.transact(apply)
    except Exception:
        return "pending"


def retire_owner_all_public_projections(db, uid, *, enabled=False,
                                        expected_client_receipt=None, expected_requested_at=None, expected_generation=None,
                                        allow_create_anchor=False):
    """Retire one exact-owner bounded chunk and all bounded Regular slots.

    Each invocation is one transaction; pending requires an explicitly authorized
    retry of the same erasure operation. No scheduler, polling or scope widening.
    Caller must pin the original exact native receipt/time and explicitly mark
    an initially authorized creation attempt. An ordinary retry cannot create
    an anchor or reset a missing progress document. A complete receipt covers
    indexed public projections only, not full account erasure or historical pages.
    """
    if (enabled is not True or getattr(db, "prefix", None) != PREFIX or type(uid) is not str
            or UID_RE.fullmatch(uid) is None or not _hex64(expected_client_receipt)
            or type(expected_requested_at) is not Timestamp or type(expected_generation) is not int
            or expected_generation<=0 or type(allow_create_anchor) is not bool):
        return "pending"
    def apply(tx):
        return prepare_owner_retirement_chunk(db, tx, uid, expected_client_receipt=expected_client_receipt,
            expected_requested_at=expected_requested_at, expected_generation=expected_generation,
            allow_create_anchor=allow_create_anchor)

    try:
        return db.transact(apply)
    except Exception:
        return "pending"


def prepare_owner_retirement_chunk(db, tx, uid, *, expected_client_receipt, expected_requested_at, expected_generation, allow_create_anchor, allow_missing_generation=False):
    from regular_firebase_direct import prepare_owner_regular_retirements, prepare_shared_signal_bump

    owner_key = sha256(uid.encode("ascii")).hexdigest()
    erasure_col, erasure_key = native_erasure_operation_path(uid)

    (config, vec_m, own_m, exp_m, *erasure_rows) = db.read(
        tx,
        ("config", "community"),
        ("communityVectorAccountVisibility", uid),
        ("communityVectorOwnerVisibility", uid),
        ("communityAccountVisibility", owner_key),
        (erasure_col, erasure_key),
        (erasure_col, erasure_key.upper()),
        ("communityAccountErasureOwnerFences", erasure_key),
        ("communityAccountErasureOwnerFences", erasure_key.upper()),
        require_complete=True,
    )
    from regular_firebase_direct import exact_owner_erasure_consent
    (generation,) = db.read(tx, ("communityAccountErasureAccountGenerations", uid), require_complete=True)
    birth = generation.fields.get("createdAtMs") if generation is not None else (expected_generation if allow_missing_generation else None)
    if birth!=expected_generation or not exact_owner_erasure_consent(db,tx,uid,birth):
        return "pending", []
    reg_writes, reg_count = prepare_owner_regular_retirements(db, tx, uid)
    # exact_owner_erasure_consent validated the same transaction's single
    # case-normalized native operation and paired receipt. Bind progress
    # to this specific operation and account generation, never a fence alone.
    operations = [row for row in erasure_rows[:2] if row is not None]
    if len(operations) != 1:
        raise Unavailable()
    operation=operations[0].fields
    if operation.get("clientReceipt")!=expected_client_receipt or operation.get("requestedAt")!=expected_requested_at:
        raise Unavailable()
    progress_path, identity = _progress_identity(owner_key,birth,operation)
    anchor_path=_anchor_path(owner_key,birth)
    from expert_image_postcommit import OWNER_PENDING, _pending_ids
    pending_anchor_path = ("communityGalleryPendingRetirementAnchors", anchor_path[1])
    pending_progress_path = ("communityGalleryPendingRetirementProgress", progress_path[1])
    owner_index, anchor, progress, pending_index, pending_anchor, pending_progress = db.read(
        tx, (OWNER_CREDITS, owner_key), anchor_path, progress_path,
        (OWNER_PENDING, owner_key), pending_anchor_path, pending_progress_path, require_complete=True)
    pending_tracked = _pending_ids(pending_index)
    pending_identity = identity | {"kind": "pending-expert"}
    ptotal, pdone, pnew_anchor = _progress_prior(pending_anchor, pending_progress, pending_identity,
        pending_tracked, allow_create=allow_create_anchor)
    tracked = _owner_credit_ids(owner_index)
    total,done,new_anchor = _progress_prior(anchor,progress,identity,tracked,allow_create=allow_create_anchor)
    if pending_tracked:
        pending_writes, pcount = prepare_owner_pending_intent_retirements(db, tx, uid, owner_key, birth, pending_tracked)
        exp_writes, exp_count = [], 0
    else:
        pending_writes, pcount = [], 0
        exp_writes, exp_count = prepare_owner_expert_credit_retirements(db, tx, owner_key,
            expected_ids=tracked, generation=birth)
    pending_remaining = pending_tracked[pcount:]
    remaining = tracked[exp_count:]
    writes = reg_writes + pending_writes + exp_writes
    if pnew_anchor is not None:
        writes.extend(_write(db, pending_anchor_path, None, pnew_anchor))
    pending_receipt = pending_identity | {"total": ptotal, "retired": pdone + pcount,
        "remaining": pending_remaining, "state": "pending" if pending_remaining else "complete"}
    writes.extend(_write(db, pending_progress_path, pending_progress, pending_receipt))
    if reg_count > 0 or exp_count > 0:
        writes.extend(prepare_shared_signal_bump(db, tx, create_if_absent=False))
    if new_anchor is not None:
        writes.extend(_write(db,anchor_path,None,new_anchor))
    receipt=identity | {"total":total,"retired":done+exp_count,"remaining":remaining,
                        "state":"pending" if remaining else "complete"}
    writes.extend(_write(db,progress_path,progress,receipt))
    # Hard conservative write-budget guard even if page shape changes in future.
    if len(writes) > 150:
        raise Unavailable()
    return ("pending" if remaining or pending_remaining else "accepted"), writes


