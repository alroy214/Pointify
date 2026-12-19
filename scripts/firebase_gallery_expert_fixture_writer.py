"""One explicitly approved synthetic Expert fixture, never a broad gallery materializer."""
from dataclasses import dataclass, replace
from datetime import datetime, timezone
from hashlib import sha256

from firebase_gallery_attribution import UID, is_match, resolve_expert_owner
from firebase_gallery_catalog import ID, Unavailable, timestamp
from firebase_gallery_expert_asset import checked_expert_asset_record
from firebase_gallery_projection import _same_fields, plan, token
from firebase_gallery_sources import PREFIX
from firestore_server import Firestore, Timestamp, native_erasure_operation_path


@dataclass(frozen=True)
class ExpertFixturePermit:
    opaque: str
    owner: str
    publication: str
    digest: str
    generation: int

    @classmethod
    def parse(cls, value):
        keys = {"schema", "approvedSynthetic", "opaqueId", "ownerUid", "publicationId", "sha256", "generation"}
        if (type(value) is not dict or value.keys() != keys or type(value["schema"]) is not int
                or value["schema"] != 1 or value["approvedSynthetic"] is not True
                or not all(is_match(value[key], ID) for key in ("opaqueId", "publicationId", "sha256"))
                or not is_match(value["ownerUid"], UID) or type(value["generation"]) is not int
                or value["generation"] <= 0):
            raise Unavailable()
        return cls(value["opaqueId"], value["ownerUid"], value["publicationId"], value["sha256"],
                   value["generation"])


def _checked_existing(asset, binding, permit):
    if asset is not None and (asset.fields.get("publicationId") != permit.publication
                              or asset.fields.get("sha256") != permit.digest):
        raise Unavailable()
    if binding is not None and any(binding.fields.get(k) != expected for k, expected in (
            ("sourceId", permit.publication), ("ownerUid", permit.owner), ("generation", permit.generation))):
        raise Unavailable()
    # An orphaned asset with no private ownership binding is an unknown state.
    if asset is not None and binding is None:
        raise Unavailable()


def _policy_flag(data, name):
    result = data.get(name)
    if type(result) is not bool:
        raise Unavailable()
    return result


def _is_visible(row):
    return row is None or row.fields.get("state") == "visible"


def _fixture_documents(permit):
    owner = permit.owner
    owner_key = sha256(owner.encode("ascii")).hexdigest()
    operations, key = native_erasure_operation_path(owner)
    return (
        ("config", "community"), ("config", "communityGallery"), ("config", "expertRecipeQueue"),
        ("communityGalleryBindings", permit.opaque),
        ("communityAccountErasureAccountGenerations", owner),
        (operations, key), (operations, key.upper()),
        ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper()),
        ("communityVectorAccountVisibility", owner), ("communityVectorOwnerVisibility", owner),
        ("communityAccountVisibility", owner_key), ("expertV2PublicMedia", permit.publication),
        ("communityGalleryExpertAssets", permit.opaque), ("communityGalleryExpertAssetBindings", permit.opaque),
    )


def _asset_for_observations(rows, permit, *, bootstrap_projection=None):
    core, gallery, expert, projected, generation = rows[:5]
    op_and_fence = rows[5:9]
    markers, source = rows[9:12], rows[12]
    if any(row is None for row in (core, gallery, expert)):
        raise Unavailable()  # No policy inference from a missing row.
    policy = (_policy_flag(core.fields, "enabled"), _policy_flag(core.fields, "publicReadEnabled"),
              _policy_flag(gallery.fields, "enabled"), _policy_flag(expert.fields, "enabled"))
    if not all(policy) or any(row is not None for row in op_and_fence) or not all(map(_is_visible, markers)):
        return None
    if generation is None or generation.fields.get("createdAtMs") != permit.generation:
        return None
    if (projected is None and bootstrap_projection is None
            or source is None or source.fields.get("status") != "published"):
        return None
    if source.fields.get("publicationVisibility", "visible") == "hidden":
        return None

    meta = projected.fields if bootstrap_projection is None else bootstrap_projection
    at = meta.get("publishedAt")
    if (meta.get("kind") != "expert" or meta.get("ownerUid") != permit.owner
            or meta.get("sourceId") != permit.publication or type(at) is not Timestamp
            or token("expert", permit.publication, at.value) != permit.opaque):
        raise Unavailable()
    owner_key = sha256(permit.owner.encode("ascii")).hexdigest()
    payload = checked_expert_asset_record(source.fields, {"sourceId": permit.publication,
                                                          "publishedAt": at.value}, owner_key)
    if payload["sha256"] != permit.digest:
        raise Unavailable()
    private = {"schema": 1, "ownerUid": permit.owner, "generation": permit.generation,
               "sourceId": permit.publication, "publishedAt": at,
               "visibility": {label: row is not None
                              for label, row in zip(("vector", "owner", "expert"), markers, strict=True)},
               "guestAssetReadEnabled": True}
    return payload, private


def reconcile_expert_fixture(db, permit, *, apply=False):
    """Evaluate exactly one approved fixture in one attested transaction.

    This legacy rehearsal remains isolated; the operator uses the stricter
    activation-only entrypoint that checks the actual index and public metadata.
    """
    permit = ExpertFixturePermit.parse(permit)
    if db.prefix != PREFIX or type(apply) is not bool:
        raise Unavailable()
    if apply and (isinstance(db, Firestore) or getattr(db, "isolated_fixture", False) is not True):
        raise Unavailable()
    return _reconcile(db, permit, apply=apply, activation_only=False)


def activate_expert_fixture(db, receipt, *, apply=False, bootstrap=False, append=False, backfill_legacy=False):
    """Pin the trusted Preview route and refuse retired data, even on operator ADC."""
    if type(db) is not Firestore or db.prefix != PREFIX or db.preview_operator_quota is not True:
        raise Unavailable()
    if (not all(type(flag) is bool for flag in (apply, bootstrap, append, backfill_legacy))
            or (bootstrap and append) or (backfill_legacy and not (bootstrap or append))):
        raise Unavailable()
    permit = ExpertFixturePermit.parse(receipt)
    if bootstrap or append:
        return _publish_new_fixture(db, permit, apply=apply, backfill_legacy=backfill_legacy, append=append)
    return _reconcile(db, permit, apply=apply, activation_only=True)


def _publish_new_fixture(db, permit, *, apply, backfill_legacy, append):
    """Create the exact new pair; append cannot replace any existing pair."""
    paths = _fixture_documents(permit)
    index_path = ("communityGalleryCandidates", "latest")
    public_path = ("communityGalleryEntries", permit.opaque)
    reads = paths + (index_path, public_path)

    def initialize(tx):
        rows = db.read(tx, *reads, require_complete=True)
        if not tx or len(rows) != len(reads):
            raise Unavailable()
        _, _, _, prior_meta = rows[:4]
        source, asset, binding, index, public = rows[12:]
        if any(row is not None for row in (prior_meta, asset, binding, public)) or source is None:
            raise Unavailable()
        if append != (index is not None):
            raise Unavailable()
        retained = _reviewed_existing_fixtures(db, tx, index, permit) if append else []
        at = source.fields.get("publishedAt")
        canonical_write = None
        if "publishedAt" not in source.fields and backfill_legacy:
            at = _legacy_expert_publication_time(db, tx, source, permit)
            canonical_write = db.write(paths[12], {"publishedAt": at}, version=source.version)
            canonical_write["updateMask"] = {"fieldPaths": ["publishedAt"]}
            # Apply existing asset checks to the exact canonical post-commit state.
            rows = list(rows)
            rows[12] = replace(source, fields={**source.fields, "publishedAt": at})
        elif append:
            # Even a source with explicit time gets the exact current attribution check.
            owner_key = sha256(permit.owner.encode("ascii")).hexdigest()
            if resolve_expert_owner(db, tx, permit.publication, owner_key) != permit.owner:
                raise Unavailable()
        if type(at) is not Timestamp:
            raise Unavailable()
        candidate = {
            "sourceId": permit.publication, "ownerUid": permit.owner, "publishedAt": at.value,
            "visibility": {label: row is not None
                           for label, row in zip(("vector", "owner", "expert"), rows[9:12], strict=True)},
        }
        cutoff = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
        manifest, public_rows, trusted_rows = plan(
            [], [candidate], cutoff=cutoff, vector_complete=True, expert_complete=True, require_presence=True
        )
        if manifest["ids"] != [permit.opaque]:
            raise Unavailable()
        public_meta = {**public_rows[permit.opaque], "publishedAt": at}
        trusted_meta = {**trusted_rows[permit.opaque], "publishedAt": at}
        desired = _asset_for_observations(rows, permit, bootstrap_projection=trusted_meta)
        if desired is None:
            raise Unavailable()
        asset_values, binding_values = desired
        if append:
            ordered = sorted(retained + [(timestamp(at.value), permit.opaque)], reverse=True)
            manifest["ids"] = [opaque for _, opaque in ordered]
        index_write = (db.write(index_path, manifest, version=index.version) if append
                       else db.write(index_path, manifest, exists=False))
        writes = [index_write, *(
            db.write(path, data, exists=False) for path, data in (
                (public_path, public_meta), (paths[3], trusted_meta),
                (paths[-2], asset_values), (paths[-1], binding_values),
            )
        )]
        if canonical_write is not None:
            writes.insert(0, canonical_write)
        return ({"eligible": True, "wouldWrite": len(writes), "applied": apply},
                writes if apply else [])

    return db.transact(initialize, read_only=not apply)


def _reviewed_existing_fixtures(db, tx, index, permit):
    """Preserve only a previously enrolled one-owner synthetic window (one or two members)."""
    data = index.fields
    ids = data.get("ids")
    if (set(data) != {"schema", "ids"} or type(data["schema"]) is not int
            or data["schema"] != 1 or type(ids) is not list or not 1 <= len(ids) <= 2
            or not all(is_match(opaque, ID) for opaque in ids) or len(set(ids)) != len(ids)
            or permit.opaque in ids or type(index.version) is not str or not index.version):
        raise Unavailable()
    pairs = (("communityGalleryEntries", opaque) for opaque in ids)
    bindings = (("communityGalleryExpertAssetBindings", opaque) for opaque in ids)
    rows = db.read(tx, *pairs, *bindings, require_complete=True)
    if len(rows) != 2 * len(ids):
        raise Unavailable()
    retained = []
    for opaque, metadata, binding in zip(ids, rows[:len(ids)], rows[len(ids):], strict=True):
        if metadata is None or binding is None:
            raise Unavailable()
        public, private = metadata.fields, binding.fields
        at = public.get("publishedAt")
        source = private.get("sourceId")
        if (not _same_fields(public, {"kind": "expert", "publishedAt": at}) or type(at) is not Timestamp
                or private.get("ownerUid") != permit.owner or type(private.get("generation")) is not int
                or private["generation"] != permit.generation or private.get("guestAssetReadEnabled") is not True
                or not is_match(source, ID) or source == permit.publication
                or not _same_fields(private.get("publishedAt"), at)
                or token("expert", source, at.value) != opaque):
            raise Unavailable()
        retained.append((timestamp(at.value), opaque))
    return retained


def _legacy_expert_publication_time(db, tx, source, permit):
    """Use Firestore creation time only after the trusted publication join."""
    owner_key = sha256(permit.owner.encode("ascii")).hexdigest()
    data = source.fields
    if ("publishedAt" in data or data.get("status") != "published"
            or data.get("publicationVisibility", "visible") != "visible"
            or data.get("ownerKey") != owner_key or data.get("sha256") != permit.digest
            or data.get("mime") != "image/png" or type(source.created) is not str
            or type(source.version) is not str or not source.version
            or resolve_expert_owner(db, tx, permit.publication, owner_key) != permit.owner):
        raise Unavailable()
    timestamp(source.created)
    return Timestamp(source.created)


def _check_index(rows, permit, desired):
    index, entry = rows
    if desired is None or index is None or entry is None:
        raise Unavailable()
    projected = desired[1]
    data = index.fields
    ids = data.get("ids")
    if (set(data) != {"schema", "ids"} or type(data["schema"]) is not int
            or data["schema"] != 1 or type(ids) is not list or not 1 <= len(ids) <= 24
            or not all(is_match(candidate, ID) for candidate in ids) or len(set(ids)) != len(ids)
            or permit.opaque not in ids
            or entry.fields != {"kind": "expert", "publishedAt": projected["publishedAt"]}):
        raise Unavailable()


def _reconcile(db, permit, *, apply, activation_only):
    paths = _fixture_documents(permit)
    prerequisites = (("communityGalleryCandidates", "latest"), ("communityGalleryEntries", permit.opaque))
    reads = paths + prerequisites if activation_only else paths

    def update(tx):
        rows = db.read(tx, *reads, require_complete=True)
        if not tx or len(rows) != len(reads):
            raise Unavailable()
        asset, binding = rows[len(paths) - 2:len(paths)]
        _checked_existing(asset, binding, permit)
        desired = _asset_for_observations(rows, permit)
        if activation_only:
            _check_index(rows[len(paths):], permit, desired)
        writes = []
        if desired is None:
            for path, row in zip(paths[-2:], (asset, binding), strict=True):
                if row is not None:
                    writes.append({"delete": db.path(path),
                                   "currentDocument": {"updateTime": row.version}})
        else:
            for path, row, values in zip(paths[-2:], (asset, binding), desired, strict=True):
                if row is None:
                    writes.append(db.write(path, values, exists=False))
                elif not _same_fields(row.fields, values):
                    writes.append(db.write(path, values, version=row.version))
        return ({"eligible": desired is not None, "wouldWrite": len(writes), "applied": apply},
                writes if apply else [])

    return db.transact(update, read_only=not apply)
