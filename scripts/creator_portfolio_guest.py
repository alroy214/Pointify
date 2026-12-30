"""Existing Render guest projection for one enrolled, current creator generation."""
from datetime import datetime, timezone
from hashlib import sha256
from hmac import digest
import json
import re
import logging
from time import monotonic
from unicodedata import category

from creator_portfolio_enrollment import (
    ALIAS, CreatorEnrollmentUnavailable, resolve_creator_enrollment,
    resolve_existing_creator_enrollment_for_owner,
)
from firebase_gallery_artifacts import _expert_png, profile_artifact
from firebase_gallery_attribution import ATTRIBUTION_BATCH, resolve_expert_owner, resolve_expert_owners_exact
from firebase_gallery_catalog import Unavailable, timestamp
from firebase_gallery_projection import token
from firebase_library_legacy_assets import read_legacy_assets
from firebase_library_legacy_witness import read_legacy_public_regular_witness
from firestore_server import Firestore, FirestoreError, Timestamp, decode_fields, gallery_deadline_scope
from regular_firestore_contract import read_current_regular_catalog_assets
from regular_native_read_batch import _NativeReadBatch, _NeedNativeReads, read_native_proofs

EXPERT_SCAN_PAGE = 16
EXPERT_SCAN_MAX_PAGES = 8
PAGE = 10
HEX = re.compile(r"[a-f0-9]{64}")
ROUTE_PREFIX = "/api/expert/v2/creator/"
ROUTE = re.compile(ROUTE_PREFIX + r"([a-f0-9]{32})/(regular|expert)/(latest|[a-f0-9]{32})(\.png)?")
SOURCE_ALIAS_ROUTE = re.compile(ROUTE_PREFIX + r"source/expert/([a-f0-9]{64})/([a-f0-9]{64})")
SOURCE_SHARE_ROUTE = re.compile(ROUTE_PREFIX + r"source/expert/share-v1/([a-f0-9]{64})/([a-f0-9]{64})")
REGULAR_SHARE_ROUTE = re.compile(ROUTE_PREFIX + r"([a-f0-9]{32})/regular/share-v1/([a-f0-9]{32})/([a-f0-9]{64})/([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,9})?Z)")
EXPERT_FIELDS = ("ownerKey", "status", "publicationVisibility", "publishedAt")


def _born(scope):
    seconds, milli = divmod(scope.generation, 1000)
    value = datetime.fromtimestamp(seconds, timezone.utc).strftime("%Y-%m-%dT%H:%M:%S")
    return timestamp(f"{value}.{milli:03d}Z")


class _CreatorDeadlineExceeded(TimeoutError):
    """The existing local request deadline (not a transport timeout)."""


def _regular_rows(db, tx, scope, check, note=lambda _: None):
    paths = [("designs", scope.uid + "_" + str(slot)) for slot in range(1, 11)]
    note("regular-slot-batch")
    rows = db.read(
        tx, *paths, mask=["ownerUid", "slot", "status", "publishedAt", "createdAt"], require_complete=True,
    )
    for slot, ((_, ident), row) in enumerate(zip(paths, rows, strict=True), 1):
        check()
        if row is None or row.fields.get("status") == "hidden":
            continue
        data = row.fields
        if data.get("ownerUid") != scope.uid or data.get("slot") != str(slot):
            raise Unavailable()
        if data.get("status") in {"draft", "withdrawn", "deleted"}:
            continue
        created, date = data.get("createdAt"), data.get("publishedAt")
        if (data.get("status") != "published" or type(created) is not Timestamp or type(date) is not Timestamp
                or timestamp(created.value) < _born(scope) or timestamp(date.value) < timestamp(created.value)):
            raise Unavailable()
        if type(db) is Firestore and db.creator_guest_alias is not None:
            db.creator_guest_dependencies.slot(scope.uid, ident, row.version, date.value)
        yield ident, row.version, date.value


def _regular_proof(db, tx, ident, version, published, note, *, binding_probe=None):
    if binding_probe is None:
        asset = _read_creator_regular_assets(db, tx, ident, version, published, note=note)
    else:
        asset = _read_creator_regular_assets(db, tx, ident, version, published, note=note, binding_probe=binding_probe)
    descriptor = asset["descriptor"]
    if (descriptor["kind"] != "vector" or type(descriptor["caption"]) is not str
            or not 1 <= len(descriptor["caption"]) <= 80):
        raise Unavailable()
    return ident, descriptor["caption"], published, asset["pngSha256"], asset["png"]


def _native_regular_proofs(db, tx, rows, check, note):
    def prove(database, transaction, row):
        ident, version, published, pair = row
        return _regular_proof(database, transaction, ident, version, published, note, binding_probe=pair)
    return read_native_proofs(db, tx, rows, check, prove)


def _regular(db, tx, scope, check, note=lambda _: None):
    # These masked existence probes only select native versus legacy proof.
    # Batch all at most ten eligible source slots in the SAME transaction.
    # Each full canonical proof below still revalidates source and binding.
    rows = tuple(_regular_rows(db, tx, scope, check, note=note))
    if not rows:
        return
    check()
    note("regular-binding-probe")
    paths = tuple(path for ident, _, _ in rows for path in _binding_probe_paths(ident))
    probes = []
    for offset in range(0, len(paths), 16):
        check()
        chunk = paths[offset:offset + 16]
        part = db.read(tx, *chunk, mask=["schema"], require_complete=True)
        if len(part) != len(chunk):
            raise Unavailable()
        probes.extend(part)
    grouped = {index: (ident, version, published, tuple(probes[index * 2:index * 2 + 2]))
               for index, (ident, version, published) in enumerate(rows)}
    native = {index: row for index, row in grouped.items() if any(value is not None for value in row[3])}
    verified = _native_regular_proofs(db, tx, native, check, note)
    for index, (ident, version, published, pair) in grouped.items():
        check()
        if index in verified:
            yield verified[index]
        else:
            yield _regular_proof(db, tx, ident, version, published, note, binding_probe=pair)


def _regular_image(db, tx, scope, cursor, check, note):
    # An image request names one opaque public slot, not a creator snapshot.
    # Match under the enrolled generation's existing key across the same ten
    # bounded slots, including absent/hidden ones, before any canonical read.
    matches = [scope.uid + "_" + str(slot) for slot in range(1, 11)
               if _opaque(scope, "regular", scope.uid + "_" + str(slot)) == cursor]
    if len(matches) != 1:
        raise Unavailable()
    eligible = [(ident, version, published)
                for ident, version, published in _regular_rows(db, tx, scope, check, note=note)
                if ident == matches[0]]
    if len(eligible) != 1:
        raise Unavailable()
    check()
    ident, version, published = eligible[0]
    row, png = _safe_row(scope, "regular", _regular_proof(db, tx, ident, version, published, note))
    if row["id"] != cursor:
        raise Unavailable()
    check()
    return png


def _binding_probe_paths(ident):
    stable_key = sha256(("pointify-regular-private-slot-v1\n" + ident).encode("ascii")).hexdigest()
    return ("regularGalleryHeads", ident), ("regularGalleryStableSlots", stable_key)


def _read_creator_regular_assets(db, tx, ident, version, published, note=lambda _: None, *, binding_probe=None):
    if binding_probe is None:
        note("regular-binding-probe")
        binding_probe = db.read(tx, *_binding_probe_paths(ident), mask=["schema"], require_complete=True)
    head, stable = binding_probe
    if head is not None or stable is not None:
        note("regular-native-assets")
        return read_current_regular_catalog_assets(db, tx, ident, source_version=version, published_at=published)
    # Only explicit absence of both canonical records permits the separate legacy proof.
    note("regular-legacy-assets")
    witness = read_legacy_public_regular_witness(db, tx, ident)
    if (witness is None or timestamp(witness.source_version) != timestamp(version)
            or witness.published_at is None or timestamp(witness.published_at) != timestamp(published)):
        raise Unavailable()
    return read_legacy_assets(db, tx, witness)


def _scan_expert(db, tx, owner_key, check, note=lambda _: None):
    query = {
        "from": [{"collectionId": "expertV2PublicMedia"}],
        "select": {"fields": [{"fieldPath": key} for key in EXPERT_FIELDS]},
        "where": {"fieldFilter": {"field": {"fieldPath": "ownerKey"}, "op": "EQUAL",
                                  "value": {"stringValue": owner_key}}},
        "orderBy": [{"field": {"fieldPath": "__name__"}, "direction": "ASCENDING"}],
        "limit": EXPERT_SCAN_PAGE,
    }
    previous = None
    result = []
    for _ in range(EXPERT_SCAN_MAX_PAGES):
        check()
        note("expert-scan")
        rows = db.request("POST", ":runQuery", {"transaction": tx, "structuredQuery": query})
        if type(rows) is not list or not rows or len(rows) > EXPERT_SCAN_PAGE + 1:
            raise Unavailable()
        count = 0
        for i, row in enumerate(rows):
            if type(row) is not dict or type(row.get("readTime")) is not str:
                raise Unavailable()
            if "document" not in row:
                if i != len(rows) - 1:
                    raise Unavailable()
                continue
            doc = row["document"]
            name = doc["name"]
            ident = name.rsplit("/", 1)[-1]
            data = decode_fields(doc["fields"])
            if (HEX.fullmatch(ident) is None or name != db.path(("expertV2PublicMedia", ident))
                    or (previous is not None and name <= previous)
                    or data.get("ownerKey") != owner_key or not data.keys() <= set(EXPERT_FIELDS)):
                raise Unavailable()
            previous = name
            count += 1
            result.append((ident, doc["createTime"], doc["updateTime"], data))
        if count > EXPERT_SCAN_PAGE:
            raise Unavailable()
        if count < EXPERT_SCAN_PAGE:
            return result
        query["startAt"] = {"values": [{"referenceValue": previous}], "before": False}
    raise Unavailable()  # Never turn a bounded partial scan into a complete creator revision.


def _experts(db, tx, scope, check, note=lambda _: None):
    note("expert-policy")
    policy, = db.read(tx, ("config", "expertRecipeQueue"), mask=["enabled"], require_complete=True)
    if policy is None or policy.fields.get("enabled") is not True:
        raise Unavailable()
    owner_key = sha256(scope.uid.encode("ascii")).hexdigest()
    eligible = []
    for ident, created, version, data in _scan_expert(db, tx, owner_key, check, note):
        check()
        status, visibility = data.get("status"), data.get("publicationVisibility", "visible")
        if status in ("hidden", "withdrawn", "deleted") or visibility == "hidden":
            continue
        if (status != "published" or visibility != "visible" or timestamp(created) < _born(scope)
                or timestamp(version) < timestamp(created)):
            raise Unavailable()
        date = data.get("publishedAt")
        if "publishedAt" in data and (type(date) is not Timestamp
                                      or timestamp(date.value) < _born(scope)
                                      or timestamp(date.value) > timestamp(version)):
            raise Unavailable()
        eligible.append((ident, created, version, data))
    pinned_guest = type(db) is Firestore and db.creator_guest_alias is not None
    for offset in range(0, len(eligible), ATTRIBUTION_BATCH):
        check()
        group = eligible[offset:offset + ATTRIBUTION_BATCH]
        if pinned_guest:
            # The transport admits only exact published current-generation records
            # observed in this same pinned owner scan. Use the existing canonical
            # attribution helper; absence/ambiguity still fails the whole snapshot.
            db.bind_creator_guest_expert_batch(group, owner_key, tx)
            resolved = resolve_expert_owners_exact(db, tx,
                [(ident, owner_key) for ident, _, _, _ in group], check, note=note)
            if any(resolved.get(ident) != scope.uid for ident, _, _, _ in group):
                raise Unavailable()
        for ident, _, version, data in group:
            check()
            if pinned_guest:
                db.bind_creator_guest_expert(ident, owner_key, tx)
            elif resolve_expert_owner(db, tx, ident, owner_key, require_complete=True, note=note) != scope.uid:
                raise Unavailable()
            # Keep payload reads single; no change to the existing byte cap or media scope.
            note("expert-selected-assets")
            (row,) = db.read(tx, ("expertV2PublicMedia", ident),
                             mask=[*EXPERT_FIELDS, "mime", "payload", "sha256", "hotspotX", "hotspotY"],
                             require_complete=True)
            if (row is None or row.version != version
                    or {key: row.fields[key] for key in EXPERT_FIELDS if key in row.fields} != data):
                raise Unavailable()
            png = _expert_png(row.fields)
            profile_artifact("expert", row.fields, owner_visible=True)
            date = data.get("publishedAt")
            yield ident, "Expert", date.value if date else None, sha256(png).hexdigest(), png


def _opaque(scope, *parts):
    data = ("pointify-creator-read-v1\n" + scope.alias + "\n" + "\n".join(parts)).encode("ascii")
    return digest(scope.cursor_key, data, "sha256").hex()[:32]


def _safe_row(scope, kind, proof):
    source, title, date, image, png = proof
    if (type(title) is not str or not 1 <= len(title) <= 80 or any(category(c).startswith("C") for c in title)
            or type(image) is not str or HEX.fullmatch(image) is None
            or type(png) is not bytes or not 0 < len(png) <= 262_144 or sha256(png).hexdigest() != image):
        raise Unavailable()
    ident = _opaque(scope, kind, source)
    return {"id": ident, "kind": kind, "title": title, "publishedAt": date, "imageSha256": image}, png


def read_creator_page(db, alias, kind, cursor, *, image=False, clock=monotonic, note=lambda _: None):
    """Always one exact read-only snapshot; no public state or caller owner IDs."""
    if (type(alias) is not str or ALIAS.fullmatch(alias) is None or kind not in ("regular", "expert")
            or (cursor is not None and (type(cursor) is not str or ALIAS.fullmatch(cursor) is None))
            or (image and cursor is None)):
        raise Unavailable()
    deadline = clock() + 20

    def check():
        if clock() >= deadline:
            raise _CreatorDeadlineExceeded()

    def read(tx):
        note("enrollment")
        scope = resolve_creator_enrollment(db, tx, alias)
        if type(db) is Firestore and db.creator_guest_alias is not None:
            db.bind_creator_guest_owner(scope.alias, scope.uid, tx)
        if image and kind == "regular":
            note("regular")
            return _regular_image(db, tx, scope, cursor, check, note), []
        sections, payloads = {}, {}
        for label, loader in (("regular", _regular), ("expert", _experts)):
            note(label)
            proofs = (loader(db, tx, scope, check, note=note) if label == "regular"
                      else loader(db, tx, scope, check, note=note))
            pairs = [_safe_row(scope, label, proof) for proof in proofs]
            section = [row for row, _ in pairs]
            payloads[label] = {row["id"]: png for row, png in pairs}
            if len({row["id"] for row in section}) != len(section):
                raise Unavailable()
            section.sort(key=lambda row: (
                row["publishedAt"] is not None,
                timestamp(row["publishedAt"]) if row["publishedAt"] is not None else ("", ""),
                row["id"],
            ), reverse=True)
            sections[label] = section
        note("projection")
        if not any(sections.values()):
            raise Unavailable()  # An alias alone never grants a public identity.
        if image:
            payload = payloads[kind].get(cursor)
            if payload is None:
                raise Unavailable()
            check()
            return payload, []
        rows = sections[kind]
        proof = sha256(json.dumps(sections, sort_keys=True, separators=(",", ":")).encode("ascii")).hexdigest()
        boundaries = [None] + [_opaque(scope, "page", kind, proof, str(i)) for i in range(PAGE, len(rows), PAGE)]
        if cursor not in boundaries:
            raise Unavailable()
        index = boundaries.index(cursor)
        check()
        return {
            "alias": scope.alias, "name": scope.public_name, "kind": kind, "cursor": cursor,
            "revision": _opaque(scope, "revision", proof),
            "items": rows[index * PAGE:(index + 1) * PAGE],
            "next": boundaries[index + 1] if index + 1 < len(boundaries) else None,
        }, []

    result = db.transact(read, read_only=True)
    check()
    return result


def _exact_expert_source(db, tx, publication, image_digest):
    # Unlike the complete creator profile, attribution names exactly one source.
    # Retain Firestore's creation/update metadata without enumerating siblings.
    name = db.path(("expertV2PublicMedia", publication))
    mask = [*EXPERT_FIELDS, "sha256"]
    rows = db.request("POST", ":batchGet", {"transaction": tx, "documents": [name],
                                         "mask": {"fieldPaths": mask}})
    if type(rows) is not list or len(rows) != 1 or type(rows[0]) is not dict:
        raise Unavailable()
    response = rows[0]
    if (set(response) != {"found", "readTime"} or type(response["readTime"]) is not str
            or type(response["found"]) is not dict):
        raise Unavailable()
    doc = response["found"]
    if (set(doc) != {"name", "fields", "createTime", "updateTime"} or doc["name"] != name
            or type(doc["fields"]) is not dict or not doc["fields"].keys() <= set(mask)
            or any(type(value) is not dict or len(value) != 1 for value in doc["fields"].values())
            or type(doc["createTime"]) is not str or type(doc["updateTime"]) is not str):
        raise Unavailable()
    try:
        data = decode_fields(doc["fields"])
        if timestamp(doc["updateTime"]) > timestamp(response["readTime"]):
            raise Unavailable()
    except (ValueError, TypeError, KeyError) as error:
        raise Unavailable() from error
    owner_key = data.get("ownerKey")
    if (type(owner_key) is not str or HEX.fullmatch(owner_key) is None
            or data.get("status") != "published" or data.get("publicationVisibility", "visible") != "visible"
            or data.get("sha256") != image_digest):
        raise Unavailable()
    return doc["createTime"], doc["updateTime"], data


def read_expert_creator_source_alias(db, publication, image_digest, *, clock=monotonic, note=lambda _: None,
                                     share_proof=False):
    """Read only an enrolled creator for one exact currently public Expert media.

    Public callers provide a published receipt and digest, never uid, handle or
    alias. Prove this selected item's complete current authority in one snapshot;
    full creator portfolio requests retain their separate complete inventory proof.
    """
    if (type(publication) is not str or HEX.fullmatch(publication) is None
            or type(image_digest) is not str or HEX.fullmatch(image_digest) is None):
        raise Unavailable()
    deadline = clock() + 20

    def check():
        if clock() >= deadline:
            raise _CreatorDeadlineExceeded()

    def read(tx):
        note("source")
        check()
        created, version, data = _exact_expert_source(db, tx, publication, image_digest)
        check()
        owner_key = data["ownerKey"]
        note("expert-owner")
        uid = resolve_expert_owner(db, tx, publication, owner_key, require_complete=True)
        if uid is None:
            raise Unavailable()
        check()
        note("enrollment")
        scope = resolve_existing_creator_enrollment_for_owner(db, tx, uid)
        if scope.uid != uid or sha256(scope.uid.encode("ascii")).hexdigest() != owner_key:
            raise Unavailable()
        check()
        note("expert-policy")
        policy, = db.read(tx, ("config", "expertRecipeQueue"), mask=["enabled"], require_complete=True)
        if policy is None or policy.fields.get("enabled") is not True:
            raise Unavailable()
        if timestamp(created) < _born(scope) or timestamp(version) < timestamp(created):
            raise Unavailable()
        date = data.get("publishedAt")
        if "publishedAt" in data and (type(date) is not Timestamp or timestamp(date.value) < _born(scope)
                                      or timestamp(date.value) > timestamp(version)):
            raise Unavailable()
        check()
        note("expert-selected-assets")
        (row,) = db.read(tx, ("expertV2PublicMedia", publication),
                         mask=[*EXPERT_FIELDS, "mime", "payload", "sha256", "hotspotX", "hotspotY"],
                         require_complete=True)
        if (row is None or row.version != version or
                {key: row.fields[key] for key in (*EXPERT_FIELDS, "sha256") if key in row.fields} != data):
            raise Unavailable()
        png = _expert_png(row.fields)
        profile = profile_artifact("expert", row.fields, owner_visible=True)
        verified, _ = _safe_row(scope, "expert", (publication, "Expert", date.value if date else None, image_digest, png))
        note("projection")
        check()
        proof = {"publicationId": publication, "sha256": image_digest,
                 "alias": scope.alias, "name": scope.public_name}
        if share_proof is True:
            # Match the automatic library producer exactly (firebase_library_exact_top).
            # This proves the intended identity/pair, not presence on GitHub.
            opaque = (token("expert", publication, date.value) if date is not None else
                      sha256(("pointify-undated-expert-v1\n" + publication).encode("ascii")).hexdigest())
            profile_digest = sha256(profile).hexdigest()
            stem = "cursor-" + sha256((opaque + image_digest + profile_digest).encode("ascii")).hexdigest()
            proof.update(schema=1, stem=stem, profileSha256=profile_digest, creatorItemId=verified["id"])
        return proof, []

    result = db.transact(read, read_only=True)
    check()
    return result


def read_regular_creator_share(db, alias, item, image_digest, published_at, *, clock=monotonic, note=lambda _: None):
    """Share proof for one already selected public portfolio row; never expose a private slot ID."""
    if (type(alias) is not str or ALIAS.fullmatch(alias) is None or type(item) is not str
            or ALIAS.fullmatch(item) is None or type(image_digest) is not str
            or HEX.fullmatch(image_digest) is None or type(published_at) is not str):
        raise Unavailable()
    expected_date = timestamp(published_at)
    deadline = clock() + 20

    def check():
        if clock() >= deadline:
            raise _CreatorDeadlineExceeded()

    def read(tx):
        note("enrollment")
        scope = resolve_creator_enrollment(db, tx, alias)
        matches = [(slot, scope.uid + "_" + str(slot)) for slot in range(1, 11)
                   if _opaque(scope, "regular", scope.uid + "_" + str(slot)) == item]
        if len(matches) != 1:
            raise Unavailable()
        slot, ident = matches[0]
        check()
        note("regular-selected-slot")
        row, = db.read(tx, ("designs", ident), mask=["ownerUid", "slot", "status", "publishedAt", "createdAt"],
                       require_complete=True)
        if row is None:
            raise Unavailable()
        data = row.fields
        created, date = data.get("createdAt"), data.get("publishedAt")
        if (data.get("ownerUid") != scope.uid or data.get("slot") != str(slot)
                or data.get("status") != "published" or type(created) is not Timestamp or type(date) is not Timestamp
                or timestamp(created.value) < _born(scope) or timestamp(date.value) < timestamp(created.value)):
            raise Unavailable()
        version, published = row.version, date.value
        if timestamp(published) != expected_date:
            raise Unavailable()
        check()
        asset = _read_creator_regular_assets(db, tx, ident, version, published, note=note)
        descriptor = asset["descriptor"]
        stem, profile = descriptor.get("stem"), asset.get("profileSha256")
        if (asset.get("visibility") != "current" or descriptor.get("kind") != "vector"
                or type(stem) is not str or re.fullmatch(r"cursor-[a-f0-9]{64}", stem) is None
                or asset.get("pngSha256") != image_digest or type(profile) is not str
                or HEX.fullmatch(profile) is None or type(asset.get("profile")) is not bytes
                or sha256(asset["profile"]).hexdigest() != profile):
            raise Unavailable()
        row, _ = _safe_row(scope, "regular", (ident, descriptor["caption"], published, image_digest, asset["png"]))
        if row["id"] != item:
            raise Unavailable()
        check()
        return {"schema": 1, "alias": scope.alias, "name": scope.public_name,
                "creatorItemId": item, "publishedAt": published, "sha256": image_digest,
                "profileSha256": profile, "stem": stem,
                "revision": _opaque(scope, "regular-share-v1", ident, version, published, image_digest, profile)}, []

    result = db.transact(read, read_only=True)
    check()
    return result


def make_creator_guest_wsgi(db_factory, *, enable_source_alias=False, enable_regular_share=False,
                            portfolio_db_factory=None):
    def respond(start, status, data):
        body = json.dumps(data, ensure_ascii=True, separators=(",", ":")).encode("ascii")
        start(status, [("Content-Type", "application/json"), ("Cache-Control", "no-store"),
                       ("Content-Length", str(len(body))), ("X-Content-Type-Options", "nosniff")])
        return [body]

    def app(env, start):
        path = env.get("PATH_INFO", "")
        match = ROUTE.fullmatch(path)
        source_match = SOURCE_ALIAS_ROUTE.fullmatch(path) if enable_source_alias is True else None
        share_match = SOURCE_SHARE_ROUTE.fullmatch(path) if enable_source_alias is True else None
        regular_share = REGULAR_SHARE_ROUTE.fullmatch(path) if enable_regular_share is True else None
        if ((match is None and source_match is None and share_match is None and regular_share is None)
                or env.get("REQUEST_METHOD") != "GET" or env.get("QUERY_STRING")
                or env.get("CONTENT_LENGTH") not in (None, "", "0") or env.get("HTTP_TRANSFER_ENCODING")):
            return respond(start, "404 Not Found", {"status": "not_found"})
        alias, kind, cursor, image = match.groups() if match else (None, None, None, None)
        phase = "initialize"
        started = monotonic()

        def note(value):
            nonlocal phase
            phase = value

        try:
            if regular_share is not None:
                data = read_regular_creator_share(db_factory(), *regular_share.groups(), note=note)
            elif source_match is not None or share_match is not None:
                publication, image_digest = (source_match or share_match).groups()
                data = read_expert_creator_source_alias(
                    db_factory(), publication, image_digest, note=note, share_proof=share_match is not None)
            elif image is None and portfolio_db_factory is not None:
                deadline = started + 20
                with gallery_deadline_scope(deadline):
                    data = read_creator_page(portfolio_db_factory(alias, deadline), alias, kind,
                                             None if cursor == "latest" else cursor, note=note)
            else:
                data = read_creator_page(db_factory(), alias, kind, None if cursor == "latest" else cursor,
                                         image=image is not None, note=note)
        except (Unavailable, CreatorEnrollmentUnavailable):
            return respond(start, "404 Not Found", {"status": "not_found"})
        except Exception as error:
            # No alias, IDs, URLs, credentials or exception text are logged.
            cause = ("local-deadline" if (isinstance(error, _CreatorDeadlineExceeded)
                      or isinstance(error, FirestoreError) and error.code == "DEADLINE_EXCEEDED"
                      and error.deadline_origin == "local-budget")
                     else "upstream-timeout" if isinstance(error, TimeoutError) else "other")
            elapsed = min(120, max(0, int((monotonic() - started) // 5) * 5))
            logging.getLogger(__name__).warning(
                "creator-guest-unavailable phase=%s cause=%s elapsedBucketSeconds=%s",
                phase, cause, elapsed,
            )
            return respond(start, "503 Service Unavailable", {"status": "unavailable"})
        if image:
            start("200 OK", [("Content-Type", "image/png"), ("Cache-Control", "no-store"),
                             ("Content-Length", str(len(data))), ("X-Content-Type-Options", "nosniff")])
            return [data]
        return respond(start, "200 OK", data)
    return app
