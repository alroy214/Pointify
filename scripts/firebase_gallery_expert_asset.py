"""In-memory exact Expert guest asset projection preview; no writer or public grant."""
from hashlib import sha256

from firebase_gallery_artifacts import _expert_png
from firebase_gallery_attribution import UID, is_match
from firebase_gallery_catalog import ID, Unavailable
from firebase_gallery_sources import PREFIX, _visible
from firebase_gallery_vector import Unavailable as InvalidMedia
from firestore_server import Timestamp


def build_expert_guest_asset(db, tx, binding):
    """Read one previously attested binding in that same protected transaction."""
    if db.prefix != PREFIX or not tx or binding.get("kind") != "expert":
        raise Unavailable()
    publication, uid = binding.get("sourceId"), binding.get("ownerUid")
    if not is_match(publication, ID) or not is_match(uid, UID):
        raise Unavailable()
    owner_key = sha256(uid.encode("ascii")).hexdigest()
    if not _visible(db, tx, uid, owner_key):
        raise Unavailable()
    row, = db.read(
        tx, ("expertV2PublicMedia", publication),
        mask=["status", "ownerKey", "publishedAt", "publicationVisibility",
              "sha256", "mime", "hotspotX", "hotspotY", "payload"],
    )
    if row is None:
        raise Unavailable()
    return checked_expert_asset_record(row.fields, binding, owner_key)


def checked_expert_asset_record(data, binding, owner_key):
    """Validate projected bytes from a caller-verified same-transaction row."""
    publication = binding["sourceId"]
    if (data.get("status") != "published" or data.get("ownerKey") != owner_key
            or data.get("publicationVisibility", "visible") != "visible"
            or data.get("publishedAt") != Timestamp(binding["publishedAt"])):
        raise Unavailable()
    try:
        image = _expert_png(data)
    except InvalidMedia:
        raise Unavailable() from None
    x, y = (data.get(field) for field in ("hotspotX", "hotspotY"))
    if not all(type(point) in (int, float) and 0 <= point <= .99 for point in (x, y)):
        raise Unavailable()
    return {"schema": 1, "publicationId": publication, "mime": "image/png",
            "sha256": data["sha256"], "hotspotX": x, "hotspotY": y, "payload": image}
