"""Read-only same-transaction candidate planner for the native CreatorInventorySource ABI."""
from datetime import datetime, timedelta, timezone
from hashlib import sha256
from hmac import digest
import re

from firebase_gallery_attribution import UID, is_match
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_sources import PREFIX, _visible, package_selected_profile
from plan_creator_github_files import _expert_bindings, _generation, _vector_bindings
from stage_github_gallery import cursor_caption

PAGE = 10
OPAQUE = re.compile(r"[a-f0-9]{32}")
HANDLE = re.compile(
    r"(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|velvet)"
    r"_(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}"
)


def _opaque(key, *parts):
    return digest(key, ("pointify-native-creator-v1\n" + "\n".join(parts)).encode("ascii"), "sha256").hex()[:32]


def _scope_plan(alias, uid, generation, name, prepared, key):
    scope = {"alias": alias, "generation": _opaque(key, "generation", alias, uid, str(generation))}
    public_pages, public_items, private_items = {}, {}, {}
    for kind in ("regular", "expert"):
        section = []
        for binding, title in prepared[kind]:
            item = _opaque(key, "item", scope["generation"], kind, binding["sourceId"])
            if item in public_items:
                raise Unavailable()
            entry = {"kind": kind, "id": item}
            public_items[item] = {"scope": scope, "entry": entry, "title": title}
            private_items[item] = {"scope": scope, "entry": entry,
                                   "ownerUid": uid, "accountGeneration": generation, **binding}
            section.append((timestamp(binding["publishedAt"]), item))
        found = [ident for _, ident in sorted(section, reverse=True)]
        revision = _opaque(key, "snapshot", scope["generation"], kind, *found)
        cursors = [None] + [_opaque(key, "page", revision, str(start // PAGE))
                             for start in range(PAGE, len(found), PAGE)]
        public_pages[kind] = [
            {"scope": scope, "kind": kind, "cursor": cursor,
             "ids": found[i * PAGE:(i + 1) * PAGE],
             "next": cursors[i + 1] if i + 1 < len(cursors) else None}
            for i, cursor in enumerate(cursors)
        ]
    return ({"identity": {"scope": scope, "name": name}, "pages": public_pages, "items": public_items},
            {"scope": scope, "ownerUid": uid, "accountGeneration": generation, "items": private_items})


def _enrollment(db, tx, alias):
    config, enrollment, prior = db.read(
        tx, ("config", "community"), ("publicCreatorIndexBindings", alias),
        ("publicCreatorProfiles", alias), require_complete=True
    )
    if (config is None or enrollment is None or prior is None
            or config.fields.get("enabled") is not True
            or config.fields.get("publicReadEnabled") is not True
            or config.fields.get("publicCreatorSplitEnabled") is not True):
        raise Unavailable()
    data, public = enrollment.fields, prior.fields
    uid, generation = data.get("uid"), data.get("generation")
    items = data.get("items")
    if (data.keys() != {"schema", "uid", "generation", "vectorMarker", "ownerMarker", "items"}
            or type(data.get("schema")) is not int or data["schema"] != 1
            or not is_match(uid, UID) or type(generation) is not int or generation <= 0
            or type(data["vectorMarker"]) is not bool or type(data["ownerMarker"]) is not bool
            or type(items) is not list or not 1 <= len(items) <= 2 or not all(is_match(item, OPAQUE) for item in items)
            or len(set(items)) != len(items) or public.keys() != {"alias", "name", "items"}
            or public["alias"] != alias or public["items"] != items):
        raise Unavailable()
    _generation(db, tx, uid, generation)
    profile, vector_marker, owner_marker = db.read(
        tx, ("profiles", uid), ("communityVectorAccountVisibility", uid),
        ("communityVectorOwnerVisibility", uid), require_complete=True,
    )
    handle = profile.fields.get("handle") if profile else None
    if (not is_match(handle, HANDLE) or profile.fields.get("displayName") != handle
            or public["name"] != "@" + handle
            or (vector_marker is not None) != data["vectorMarker"]
            or (owner_marker is not None) != data["ownerMarker"]
            or not _visible(db, tx, uid)):
        raise Unavailable()
    return uid, generation, public["name"]


def plan_public_creator_inventory(db, *, alias, opaque_key):
    """Return distinct public/private candidate state; no receipt publication or client access."""
    if db.prefix != PREFIX or not is_match(alias, OPAQUE) or type(opaque_key) is not bytes or len(opaque_key) != 32:
        raise Unavailable()

    def read(tx):
        if not tx:
            raise Unavailable()
        uid, generation, name = _enrollment(db, tx, alias)
        owner_key = sha256(uid.encode("ascii")).hexdigest()
        vector = list(_vector_bindings(db, tx, uid))
        experts = list(_expert_bindings(db, tx, uid, owner_key)) if _visible(db, tx, uid, owner_key) else []
        created = datetime(1970, 1, 1, tzinfo=timezone.utc) + timedelta(milliseconds=generation)
        cutoff = timestamp(created.isoformat().replace("+00:00", "Z"))
        prepared = {"regular": [], "expert": []}
        for kind, bindings in (("regular", vector), ("expert", experts)):
            for binding in bindings:
                if timestamp(binding["publishedAt"]) < cutoff:
                    continue  # Older account incarnation is not eligible in this scope.
                # Unsupported current public media aborts the candidate, rather than presenting half a portfolio.
                payload = package_selected_profile(db, tx, binding)
                prepared[kind].append((binding, cursor_caption(binding["kind"], payload)))
        return _scope_plan(alias, uid, generation, name, prepared, opaque_key), []

    return db.transact(read, read_only=True)
