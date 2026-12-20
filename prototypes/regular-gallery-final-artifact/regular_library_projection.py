"""Review-only same-transaction Regular final artifact → gallery projection."""
from dataclasses import dataclass
from hashlib import sha256
import re

from firebase_gallery_projection import token
from firebase_gallery_vector import Unavailable, vector_profile
from firebase_library_source_snapshot import COLLECTIONS, PrivateCatalogRow
from firebase_library_visibility_review import _owner_allowed
from firestore_server import Timestamp
from regular_final_contract import RegularFinalSnapshot, Versioned, _hex, select_saved_regular_png
from regular_firestore_contract import DESIGN, PREFIX, resolve_regular_links
from stage_github_gallery import cursor_caption

# Exact existing native creator index and public profile format. Not an alias issuer.
_ALIAS = re.compile(r"[a-f0-9]{32}")
_HANDLE = re.compile(
    r"(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|velvet)"
    r"_(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}"
)


@dataclass(frozen=True)
class RegularGalleryProjection:
    stem: str
    caption: str
    published_at: str
    png: bytes
    profile: bytes
    # An actual existing verified public alias, not a claim that a GitHub page is live.
    creator_alias: str | None

    def library_entry(self):
        return {"row": {"kind": "vector", "stem": self.stem, "caption": self.caption,
                        "publishedAt": self.published_at},
                "pngDigest": sha256(self.png).hexdigest(),
                "profileDigest": sha256(self.profile).hexdigest()}

    def creator_row(self):
        if self.creator_alias is None:
            raise Unavailable()
        return "regular", self.caption, self.stem, self.png, self.profile


def _verify_alias(db, tx, alias, uid, generation, config):
    if alias is None:
        # No hint/proof is not a discovery grant. Never guess an alias.
        return None
    if type(alias) is not str or not _ALIAS.fullmatch(alias) or config.get("publicCreatorSplitEnabled") is not True:
        raise Unavailable()
    binding, public, profile, vector, owner = db.read(
        tx, ("publicCreatorIndexBindings", alias), ("publicCreatorProfiles", alias),
        ("profiles", uid), ("communityVectorAccountVisibility", uid),
        ("communityVectorOwnerVisibility", uid), require_complete=True,
    )
    if any(record is None for record in (binding, public, profile)):
        raise Unavailable()
    fields = binding.fields
    items = fields.get("items")
    handle = profile.fields.get("handle")
    if (fields.keys() != {"schema", "uid", "generation", "vectorMarker", "ownerMarker", "items"}
            or type(fields.get("schema")) is not int or fields["schema"] != 1 or fields["uid"] != uid
            or type(fields["generation"]) is not int or fields["generation"] != generation
            or fields["vectorMarker"] is not (vector is not None) or fields["ownerMarker"] is not (owner is not None)
            or any(marker is not None and marker.fields.get("state") != "visible" for marker in (vector, owner))
            or type(items) is not list or not 1 <= len(items) <= 2
            or any(type(item) is not str or not _ALIAS.fullmatch(item) for item in items)
            or len(set(items)) != len(items) or type(handle) is not str or not _HANDLE.fullmatch(handle)
            or profile.fields.get("displayName") != handle
            or public.fields != {"alias": alias, "name": "@" + handle, "items": items}):
        raise Unavailable()
    return alias


def _versioned(row):
    if row is None:
        raise Unavailable()
    return Versioned(row.fields, row.version)


def project_current_regular(db, tx, source, *, alias_hint=None, enabled=False):
    """Read only inside the calling complete library snapshot.

    A source row or alias hint is only a selector, never a grant. Re-read
    exact current authority and saved artifacts before projecting any bytes.
    This does not assert whole-inventory or independently hosted asset proof.
    """
    if (enabled is not True or getattr(db, "prefix", None) != PREFIX
            or type(tx) is not str or not tx or type(source) is not PrivateCatalogRow):
        raise Unavailable()
    root = f"{PREFIX}/designs/"
    if type(source.name) is not str or not source.name.startswith(root):
        raise Unavailable()
    design = source.name[len(root):]
    match = DESIGN.fullmatch(design)
    if match is None:
        raise Unavailable()
    uid, slot = match.groups()
    current, head, community, gallery = db.read(
        tx, ("designs", design), ("regularGalleryHeads", design),
        ("config", "community"), ("config", "communityGallery"), require_complete=True,
    )
    if any(doc is None for doc in (current, head, community, gallery)):
        raise Unavailable()
    config = community.fields
    if (config.get("enabled") is not True or config.get("publicReadEnabled") is not True
            or gallery.fields.get("enabled") is not True):
        raise Unavailable()
    fields = current.fields
    stamp = head.fields.get("committedAt")
    nonce = head.fields.get("operationId")
    candidate = {"schema": 1, "operationId": nonce, "committedAt": stamp}
    projection = {key: fields[key] for key in COLLECTIONS["designs"][1] if key in fields}
    if (current.version != source.version or projection != source.fields or fields.get("ownerUid") != uid
            or fields.get("slot") != slot or fields.get("status") != "published"
            or type(stamp) is not Timestamp or source.published_at != stamp.value
            or fields.get("publishedAt") != stamp or fields.get("updatedAt") != stamp
            or type(head.fields.get("schema")) is not int or head.fields != candidate
            or not _hex(nonce) or head.version != current.version):
        raise Unavailable()
    generation, owner_public = _owner_allowed(db, tx, uid, sha256(uid.encode("ascii")).hexdigest())
    if owner_public is not True:
        raise Unavailable()
    links = resolve_regular_links(design, generation, nonce, current.version)
    receipt, final, pointer, saved = db.read(
        tx, ("regularGalleryOperations", nonce), links.final, links.pointer, links.png, require_complete=True,
    )
    if (receipt is None or receipt.version != current.version or type(receipt.fields.get("schema")) is not int
            or receipt.fields != candidate | {"designId": design, "action": "publish"}):
        raise Unavailable()
    work = links.work
    png = select_saved_regular_png(RegularFinalSnapshot(
        _versioned(current), work.publication_key, work.incarnation, generation, True, True,
        _versioned(final), _versioned(pointer), _versioned(saved),
    ), expected_operation=work.operation, enabled=True)
    profile = vector_profile(fields, owner_visible=True)
    alias = _verify_alias(db, tx, alias_hint, uid, generation, config)
    opaque = token("vector", design, stamp.value)
    stem = "cursor-" + sha256(opaque.encode("ascii") + sha256(profile).digest() + sha256(png).digest()).hexdigest()
    return RegularGalleryProjection(stem, cursor_caption("vector", profile), stamp.value, png, profile, alias)
