"""Review-only same-snapshot Event Gallery plan; no filesystem or GitHub writes."""
from datetime import datetime, timedelta, timezone
from hashlib import sha256

from authorize_gallery_operation import PREFIX, _valid_ready
from firebase_gallery_attribution import UID, is_match
from firebase_gallery_catalog import ID, Unavailable, timestamp
from firebase_gallery_sources import _visible
from firestore_server import native_erasure_operation_path
from stage_github_gallery import build


def _current_public_selection(db, tx, binding, pending):
    action, publication = pending
    kind, source = binding["kind"], binding["sourceId"]
    if kind == "expert":
        if action == "hide" and source == publication:
            raise Unavailable()
        uid = binding.get("ownerUid")
        if not is_match(uid, UID):
            raise Unavailable()
        owner_key = sha256(uid.encode("ascii")).hexdigest()
    elif kind == "vector":
        uid = source.rsplit("_", 1)[0]
        if not is_match(uid, UID):
            raise Unavailable()
        owner_key = None
    else:
        raise Unavailable()
    collection, key = native_erasure_operation_path(uid)
    generation, *blocked = db.read(
        tx, ("communityAccountErasureAccountGenerations", uid), (collection, key), (collection, key.upper()),
        ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper()),
        require_complete=True,
    )
    gen = generation.fields.get("createdAtMs") if generation else None
    if (type(gen) is not int or gen <= 0 or any(row is not None for row in blocked)
            or not _visible(db, tx, uid, owner_key)):
        raise Unavailable()
    at = datetime(1970, 1, 1, tzinfo=timezone.utc) + timedelta(milliseconds=gen)
    if timestamp(binding["publishedAt"]) < timestamp(at.isoformat().replace("+00:00", "Z")):
        raise Unavailable()


def prepare_current_operation_gallery(db, readme, *, opaque_operation, cutoff, review_enabled=False, preview_builder=None, observed_version=None):
    """Trusted opt-in review callable. Never emit any artifact outside memory."""
    if (review_enabled is not True or db.prefix != PREFIX or not is_match(opaque_operation, ID)
            or type(readme) is not str):
        raise Unavailable()
    return build(
        db, readme, cutoff=cutoff,
        operation_gate=lambda db, tx: _valid_ready(db, tx, opaque_operation, observed_version=observed_version),
        selection_gate=_current_public_selection,
        **({"preview_builder": preview_builder} if preview_builder is not None else {}),
    )


def prepare_current_regular_gallery_event(stable_id, oidc_token_for_audience, *, load_verified_assets=None):
    """Separate Regular review route; the existing Expert preparation is unchanged.

    The actual gallery candidate remains unavailable until a protected reader
    supplies both exact saved bytes. A retired proof yields invalidation only.
    """
    from regular_render_gallery_preflight import prepare_regular_event
    return prepare_regular_event(stable_id, oidc_token_for_audience, load_verified_assets)
