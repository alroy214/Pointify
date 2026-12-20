"""Prepare a creator-only GitHub review bundle; never write to GitHub or Firebase."""
from dataclasses import dataclass
from hashlib import sha256
import json
from posixpath import dirname, relpath
import re
from firebase_gallery_attribution import is_match
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_projection import token
from firebase_gallery_sources import PREFIX, _visible, package_selected_profile
from firestore_server import Timestamp, native_erasure_operation_path
from plan_creator_github_files import _expert_bindings, _generation, _vector_bindings
from plan_native_creator_inventory import HANDLE, OPAQUE, _enrollment
from render_creator_github_files import CAPTION, STEM, _name
from stage_github_gallery import cursor_caption, preview_png

RELEASE = "https://github.com/alroy214/Pointify/releases/download/community-creator-gallery/"
VECTOR_CAPTION = re.compile(r"Pointer (?:10|[1-9])")


@dataclass(frozen=True)
class ReviewBundle:
    public_files: dict
    release_assets: dict
    retire_files: tuple
    retire_assets: tuple
    manifest: dict


def _validated_previous(previous, alias):
    if previous is None:
        return set(), set()
    if (type(previous) is not dict or previous.keys() != {"schema", "alias", "stems"}
            or type(previous["schema"]) is not int or previous["schema"] != 1 or previous["alias"] != alias):
        raise Unavailable()
    stems = previous["stems"]
    if (type(stems) is not list or len(stems) > 34 or not all(is_match(stem, STEM) for stem in stems)
            or len(set(stems)) != len(stems)):
        raise Unavailable()
    files = {_directory(alias) + "/README.md"} if stems else set()
    files.update(_directory(alias) + "/cursors/" + stem + ".md" for stem in stems)
    assets = {_asset_basename(alias, stem, suffix) for stem in stems for suffix in ("png", "pointify")}
    return files, assets


def _directory(alias):
    return f"docs/community-creator-previews/{alias}"


def _asset_basename(alias, stem, suffix):
    return f"{alias}-{stem}.{suffix}"


def _thumbnail(alias, stem, caption):
    png = RELEASE + _asset_basename(alias, stem, "png")
    return f'<img src="{png}" alt="{caption} cursor" width="260">'


def _downloads(alias, stem):
    image = RELEASE + _asset_basename(alias, stem, "png")
    profile = RELEASE + _asset_basename(alias, stem, "pointify")
    return f"[**Download image**]({image}) · [**Download cursor profile**]({profile})"


def _render(alias, name, rows, previous):
    previous_files, previous_assets = _validated_previous(previous, alias)
    files, assets = {}, {}
    by_section = {"regular": [], "expert": []}
    stems = set()
    for section, caption, stem, png, file in rows:
        if (section not in by_section
                or not (caption in CAPTION or (section == "regular" and is_match(caption, VECTOR_CAPTION)))
                or not is_match(stem, STEM) or stem in stems):
            raise Unavailable()
        stems.add(stem)
        by_section[section].append((caption, stem))
        for suffix, data in (("png", png), ("pointify", file)):
            if type(data) is not bytes or not data:
                raise Unavailable()
            assets[_asset_basename(alias, stem, suffix)] = data
        files[_directory(alias) + "/cursors/" + stem + ".md"] = "\n\n".join((
            "# " + caption, _thumbnail(alias, stem, caption), _downloads(alias, stem),
            "[Back to creator profile](../README.md)",
        )) + "\n"
    if rows:
        profile = ["<h1>" + _name(name) + "</h1>"]
        for section in ("regular", "expert"):
            profile.append("## " + section.capitalize())
            if not by_section[section]:
                profile.append("No public cursors in this section.")
            for caption, stem in by_section[section]:
                detail = f"./cursors/{stem}.md"
                profile += [f"### [{caption}]({detail})",
                            f'<a href="{detail}">{_thumbnail(alias, stem, caption)}</a>',
                            _downloads(alias, stem)]
        files[_directory(alias) + "/README.md"] = "\n\n".join(profile) + "\n"
    manifest = {"schema": 1, "alias": alias, "stems": sorted(stems)}
    return ReviewBundle(files, assets, tuple(sorted(previous_files - files.keys())),
                        tuple(sorted(previous_assets - assets.keys())), manifest)


def _confirmed_revoked(db, tx, permit):
    """Only positive private authority triggers full retirement; missing/disconnected is not erase."""
    uid, generation = permit["uid"], permit["generation"]
    guard, key = native_erasure_operation_path(uid)
    paths = (("publicCreatorIndexBindings", permit["alias"]),
             ("communityAccountErasureAccountGenerations", uid),
             (guard, key), (guard, key.upper()),
             ("communityAccountErasureOwnerFences", key), ("communityAccountErasureOwnerFences", key.upper()),
             ("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid))
    enrollment, current, *markers = db.read(tx, *paths, require_complete=True)
    if (enrollment is None or enrollment.fields.get("uid") != uid
            or enrollment.fields.get("generation") != generation):
        return False
    at = current.fields.get("createdAtMs") if current else None
    return (any(row is not None for row in markers[:4])
            or (type(at) is int and at > 0 and at != generation)
            or any(row is not None and row.fields.get("state") == "hidden" for row in markers[4:]))


def _review_creator_alias(db, tx, alias, *, allow_expert_enrollment):
    """Read the existing alias authority; the private empty pilot state stays unpublished."""
    if allow_expert_enrollment is not True:
        return (*_enrollment(db, tx, alias), False)
    config, index, legacy = db.read(
        tx, ("config", "community"), ("publicCreatorIndexBindings", alias),
        ("publicCreatorProfiles", alias), require_complete=True,
    )
    if index is None or index.fields.get("items") != []:
        return (*_enrollment(db, tx, alias), False)
    from firebase_gallery_attribution import UID

    saved = index.fields
    uid, generation = saved.get("uid"), saved.get("generation")
    if (legacy is not None or config is None or config.fields.get("enabled") is not True
            or config.fields.get("publicReadEnabled") is not True
            or saved.keys() != {"schema", "uid", "generation", "vectorMarker", "ownerMarker", "items"}
            or type(saved["schema"]) is not int or saved["schema"] != 1
            or not is_match(uid, UID) or type(generation) is not int or generation <= 0
            or type(saved["vectorMarker"]) is not bool or type(saved["ownerMarker"]) is not bool):
        raise Unavailable()
    _generation(db, tx, uid, generation)
    profile, vector, owner = db.read(
        tx, ("profiles", uid), ("communityVectorAccountVisibility", uid),
        ("communityVectorOwnerVisibility", uid), require_complete=True,
    )
    handle = profile.fields.get("handle") if profile else None
    if (not is_match(handle, HANDLE) or profile.fields.get("displayName") != handle
            or (vector is not None) != saved["vectorMarker"]
            or (owner is not None) != saved["ownerMarker"] or not _visible(db, tx, uid)):
        raise Unavailable()
    return uid, generation, "@" + handle, True


def prepare_creator_github_bundle(
        db, *, reviewed_permit, deployed_cutover, previous=None, allow_expert_enrollment=False):

    """Plan a current complete review tree for one previously approved creator permit.

    The private permit is supplied only by the trusted operator following checked
    forward enrollment, never from a web/Android rider or repo-supplied config.
    Returns bytes for review, not a deployed status or a write authorization.
    """
    from firebase_gallery_attribution import UID

    permit = reviewed_permit
    if (db.prefix != PREFIX or type(permit) is not dict
            or permit.keys() != {"schema", "alias", "uid", "generation", "enrolledAt"}
            or type(permit["schema"]) is not int or permit["schema"] != 1
            or not is_match(permit["alias"], OPAQUE) or not is_match(permit["uid"], UID)
            or type(permit["generation"]) is not int or permit["generation"] <= 0
            or timestamp(permit["enrolledAt"]) < timestamp(deployed_cutover)):
        raise Unavailable()
    alias, expected_uid, expected_generation = permit["alias"], permit["uid"], permit["generation"]
    _validated_previous(previous, alias)
    def read(tx):
        if not tx:
            raise Unavailable()
        if previous is not None and _confirmed_revoked(db, tx, permit):
            return _render(alias, "", [], previous), []
        uid, generation, name, expert_first = _review_creator_alias(
            db, tx, alias, allow_expert_enrollment=allow_expert_enrollment,
        )
        if uid != expected_uid or generation != expected_generation:
            raise Unavailable()
        first_inventory = previous is None or not previous["stems"]
        attested_expert_time = permit["enrolledAt"] if expert_first and first_inventory else None
        rows = _current_rows(db, tx, uid, generation, attested_expert_time=attested_expert_time)
        return _render(alias, name, rows, previous), []

    return db.transact(read, read_only=True)


def _vector_caption(db, tx, binding, uid, fallback):
    slot = binding["sourceId"].rsplit("_", 1)[-1]
    row, = db.read(tx, ("designs", binding["sourceId"]), require_complete=True,
                   mask=["ownerUid", "slot", "title", "status", "publishedAt"])
    if (row is None or row.fields.get("ownerUid") != uid or row.fields.get("slot") != slot
            or row.fields.get("status") != "published"):
        raise Unavailable()
    at = row.fields.get("publishedAt")
    if at is None or timestamp(at.value) != timestamp(binding["publishedAt"]):
        raise Unavailable()
    title = "Pointer " + slot
    return title if is_match(title, VECTOR_CAPTION) and row.fields.get("title") == title else fallback


def _current_rows(db, tx, uid, generation, *, attested_expert_time=None):
    from datetime import datetime, timedelta, timezone
    min_time = (datetime(1970, 1, 1, tzinfo=timezone.utc)
                + timedelta(milliseconds=generation)).isoformat().replace("+00:00", "Z")
    owner_key = sha256(uid.encode("ascii")).hexdigest()
    by_section = {
        "regular": list(_vector_bindings(db, tx, uid)),
        "expert": list(_expert_bindings(db, tx, uid, owner_key)) if _visible(db, tx, uid, owner_key) else [],
    }
    rows = []
    required_at = timestamp(attested_expert_time) if attested_expert_time is not None else None
    found_attested_expert = False
    for section, bindings in by_section.items():
        ordered = sorted(bindings, reverse=True, key=lambda row: (timestamp(row["publishedAt"]), row["sourceId"]))
        for binding in ordered:
            if timestamp(binding["publishedAt"]) < timestamp(min_time):
                continue
            kind = binding["kind"]
            profile = package_selected_profile(db, tx, binding)
            png = preview_png(kind, profile)
            if kind == "expert" and timestamp(binding["publishedAt"]) == required_at:
                # Re-read the explicit field: the gallery's legacy create-time inference
                # remains useful for display, but cannot enroll a new creator.
                at, = db.read(
                    tx, ("expertV2PublicMedia", binding["sourceId"]),
                    mask=["publishedAt"], require_complete=True,
                )
                saved_time = at.fields.get("publishedAt") if at else None
                found_attested_expert |= (
                    type(saved_time) is Timestamp and timestamp(saved_time.value) == required_at
                )
            ident = token(kind, binding["sourceId"], binding["publishedAt"])
            stem = "cursor-" + sha256(ident.encode("ascii") + sha256(profile).digest()
                                     + sha256(png).digest()).hexdigest()
            label = cursor_caption(kind, profile)
            if section == "regular":
                label = _vector_caption(db, tx, binding, uid, label)
            rows.append((section, label, stem, png, profile))
    if required_at is not None and not found_attested_expert:
        raise Unavailable()
    return rows


def rehearse_current_creator(db, *, approved_alias):
    """Exact two-section inventory rehearsal; never substitute for forward enrollment."""
    if db.prefix != PREFIX or not is_match(approved_alias, OPAQUE):
        raise Unavailable()

    def read(tx):
        if not tx:
            raise Unavailable()
        uid, generation, name = _enrollment(db, tx, approved_alias)
        rows = _current_rows(db, tx, uid, generation)
        bundle = _render(approved_alias, name, rows, None)
        offline = {
            rel: ("> Local review only. Not published.\\n\\n" + body).replace(
                RELEASE, relpath("release-assets", dirname("git-tree/" + rel)) + "/"
            )
            for rel, body in bundle.public_files.items()
        }
        inventory = {
            "currentComplete": True,
            "regularCount": sum(row[0] == "regular" for row in rows),
            "expertCount": sum(row[0] == "expert" for row in rows),
            "pointer2Proven": any(row[:2] == ("regular", "Pointer 2") for row in rows),
            "publicationApprovedByThisRehearsal": False,
        }
        return (ReviewBundle(offline, bundle.release_assets, (), (), bundle.manifest), inventory), []

    return db.transact(read, read_only=True)


def write_review_directory(bundle, output):
    """Write private staging output only into a new local directory."""
    output.mkdir(parents=False, exist_ok=False)
    markdown, assets = output / "git-tree", output / "release-assets"
    markdown.mkdir()
    assets.mkdir()
    for rel, content in bundle.public_files.items():
        path = markdown / rel
        path.parent.mkdir(exist_ok=True, parents=True)
        path.write_text(content, encoding="utf-8")
    for file, data in bundle.release_assets.items():
        (assets / file).write_bytes(data)
    review = {
        "manifest": bundle.manifest,
        "verifyReleaseSha256": {file: sha256(data).hexdigest() for file, data in bundle.release_assets.items()},
        "retireGitFiles": list(bundle.retire_files),
        "retireReleaseAssets": list(bundle.retire_assets),
    }
    (output / "local-review.json").write_text(json.dumps(review, indent=2, sort_keys=True) + "\n", encoding="utf-8")
