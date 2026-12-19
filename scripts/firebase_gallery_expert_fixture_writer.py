"""One explicitly approved synthetic Expert fixture, never a broad gallery materializer."""
from dataclasses import dataclass
from hashlib import sha256

from firebase_gallery_attribution import UID, is_match
from firebase_gallery_catalog import ID, Unavailable
from firebase_gallery_expert_asset import checked_expert_asset_record
from firebase_gallery_projection import _same_fields, token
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


def _asset_for_observations(rows, permit):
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
    if projected is None or source is None or source.fields.get("status") != "published":
        return None
    if source.fields.get("publicationVisibility", "visible") == "hidden":
        return None

    meta = projected.fields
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


def activate_expert_fixture(db, receipt, *, apply=False):
    """Pin the trusted Preview route and refuse retired data, even on operator ADC."""
    if type(db) is not Firestore or db.prefix != PREFIX or db.preview_operator_quota is not True:
        raise Unavailable()
    if type(apply) is not bool:
        raise Unavailable()
    return _reconcile(db, ExpertFixturePermit.parse(receipt), apply=apply, activation_only=True)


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
