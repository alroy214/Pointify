"""Real Firestore transactions behind the typed renderer; no HTTP server or third-party model."""
from dataclasses import dataclass
from datetime import datetime, timezone, timedelta
from hashlib import sha256
from hmac import compare_digest
import re
from secrets import token_urlsafe

from expert_media_ingest import MAX_BYTES, SHA256, UID, _hotspot, _verify_actual, require
from firestore_server import FirestoreError, Timestamp

RECEIPT = re.compile(r"[A-Za-z0-9_-]{43}")
CATEGORIES = frozenset(("classic", "minimal", "dex", "creative", "other"))
SHAPES = frozenset(("Arrow", "ClassicArrow", "SlimArrow", "LinkHand", "TextBeam", "Dot",
                    "Diamond", "Ring", "Cross", "Triangle", "ModernDex"))
DRAFT_KEYS = frozenset(("ownerUid", "slot", "title", "description", "category", "version",
                        "pointer", "hasImage", "status", "rating", "createdAt", "updatedAt"))
POINTER_KEYS = frozenset(("shape", "fill", "outline", "size", "stroke", "opacity", "x", "y"))

def utcnow():
    return datetime.now(timezone.utc)

def stamp(dt):
    return Timestamp(dt.isoformat(timespec="microseconds").replace("+00:00", "Z"))

def date(value):
    require(type(value) is Timestamp, "invalid expiry")
    return datetime.fromisoformat(value.value.replace("Z", "+00:00"))

def value(doc):
    return doc.fields if doc is not None else {}

def active(member, now):
    hold = value(member).get("accountDeletionHold", False)
    return hold is False or (type(hold) is Timestamp and date(hold) <= now)

def erasure_allows_legacy_write(db, tx, uid):
    # Exact #159 trusted account marker, read inside each Admin transaction.
    # A precisely reported missing marker preserves pre-fence compatibility;
    # an omitted/malformed response must not masquerade as absence.
    name = db.path(("communityAccountVisibility", sha256(uid.encode("utf-8")).hexdigest()))
    rows = db.request("POST", ":batchGet", {
        "documents": [name], "transaction": tx, "mask": {"fieldPaths": ["state"]},
    })
    if type(rows) is not list or len(rows) != 1 or type(rows[0]) is not dict:
        raise FirestoreError("ERASURE_FENCE_UNAVAILABLE")
    row = rows[0]
    if row.get("missing") == name and "found" not in row:
        return True
    found = row.get("found")
    if "missing" in row or type(found) is not dict or found.get("name") != name:
        raise FirestoreError("ERASURE_FENCE_UNAVAILABLE")
    typed = found.get("fields")
    state = typed.get("state") if type(typed) is dict else None
    # Reversible Hide behavior is unchanged here; no additional public route.
    return state in ({"stringValue": "visible"}, {"stringValue": "hidden"})


def ranged(value, low, high):
    return type(value) in (int, float) and low <= value <= high

def digest_match(a, b):
    return (type(a) is str and type(b) is str and bool(SHA256.fullmatch(a))
            and bool(SHA256.fullmatch(b)) and compare_digest(a, b))


@dataclass(frozen=True)
class Review:
    receipt: str
    design_id: str
    expires: Timestamp
    media: dict


class DurableExpertPublisher:
    def __init__(self, db, recipe_spec, renderer, clock=utcnow):
        self.db, self.spec, self.renderer, self.clock = db, recipe_spec, renderer, clock

    @staticmethod
    def owner(principal):
        uid = principal.uid
        require(principal.email_verified is True and type(uid) is str and UID.fullmatch(uid)
                and uid not in (".", ".."), "verified owner required")
        return uid

    @staticmethod
    def receipt_id(receipt):
        require(type(receipt) is str and bool(RECEIPT.fullmatch(receipt)), "receipt unavailable")
        return sha256(receipt.encode("ascii")).hexdigest()

    def gate(self, uid, now, community, expert, member):
        cfg, ec = value(community), value(expert)
        users = ec.get("pilotUids", [])
        require(cfg.get("enabled") is True and cfg.get("writesEnabled") is True
                and ec.get("enabled") is True and type(users) is list and 1 <= len(users) <= 10
                and uid in users and active(member, now), "publication unavailable")

    def draft_fields(self, draft, uid, slot):
        doc = value(draft)
        require(set(doc) == DRAFT_KEYS and doc["ownerUid"] == uid and doc["slot"] == str(slot)
                and doc["title"] == f"Pointer {slot}" and doc["description"] == ""
                and doc["category"] in CATEGORIES and type(doc["version"]) is int and doc["version"] == 1
                and doc["hasImage"] is False and doc["status"] == "draft"
                and type(doc["rating"]) is int and doc["rating"] == 0
                and type(doc["createdAt"]) is Timestamp and type(doc["updatedAt"]) is Timestamp, "eligible draft required")
        pointer = doc["pointer"]
        require(type(pointer) is dict and set(pointer) == POINTER_KEYS and pointer["shape"] in SHAPES
                and all(type(pointer[k]) is int and -16777216 <= pointer[k] <= -1 for k in ("fill", "outline"))
                and ranged(pointer["size"], 16, 64) and ranged(pointer["stroke"], 0, 4)
                and ranged(pointer["opacity"], 0.1, 1)
                and all(ranged(pointer[k], 0, 0.9900000095367432) for k in ("x", "y")), "invalid draft pointer")
        return doc

    def paths(self, uid, slot):
        design_id = f"{uid}_{slot}"
        design = ("designs", design_id)
        return design_id, design, (*design, "payload", "icon"), ("expertPublications", design_id), (
            "expertPublications", design_id, "media", "current"), ("expertCatalog", design_id)

    @staticmethod
    def gates(uid):
        return ("config", "community"), ("config", "expertMedia"), ("members", uid)

    @staticmethod
    def bounded_media(rendered, mime):
        payload = rendered.payload
        require(type(payload) is bytes and 0 < len(payload) <= MAX_BYTES
                and _hotspot(rendered.hotspot_x) and _hotspot(rendered.hotspot_y)
                and ranged(rendered.hotspot_x, 0, 0.9900000095367432)
                and ranged(rendered.hotspot_y, 0, 0.9900000095367432), "invalid renderer result")
        actual = _verify_actual(payload, mime)
        return {"schema": 1, "mime": mime, "payload": payload, "canvasWidth": actual.width,
                "canvasHeight": actual.height, "hotspotX": rendered.hotspot_x, "hotspotY": rendered.hotspot_y,
                "frameCount": len(actual.frame_delays_ms) or 1, "cycleMs": sum(actual.frame_delays_ms),
                "sha256": sha256(payload).hexdigest()}

    def generate(self, principal, *, wire):
        uid = self.owner(principal)
        slot, recipe = self.spec.parse_json(wire)
        design_id, design, legacy, publication, child, catalog = self.paths(uid, slot)
        lock = ("expertStageLocks", uid)
        gates = self.gates(uid)
        receipt = token_urlsafe(32)
        ticket = ("expertStages", self.receipt_id(receipt))

        def draft_snapshot(tx):
            require(erasure_allows_legacy_write(self.db, tx, uid), "account cleanup pending")
            c, e, membership, draft, old, image, entry, media, row = self.db.read(
                tx, *gates, design, lock, legacy, publication, child, catalog)
            now = self.clock()
            self.gate(uid, now, c, e, membership)
            self.draft_fields(draft, uid, slot)
            require(image is None and entry is None and media is None and row is None, "slot already has media")
            require(old is None or date(old.fields["expiresAt"]) <= now, "review already pending")
            previous_id = value(old).get("ticket")
            writes = [self.db.write(lock, {"ticket": ticket[1], "state": "rendering",
                                          "expiresAt": stamp(now + timedelta(minutes=5))},
                                    exists=False if old is None else None, version=None if old is None else old.version)]
            if value(old).get("state") == "pending" and type(previous_id) is str and SHA256.fullmatch(previous_id):
                old_path = ("expertStages", previous_id)
                [previous] = self.db.read(tx, old_path)
                if previous is not None:
                    item = previous.fields
                    require(item.get("ownerUid") == uid and item.get("state") == "pending"
                            and date(item["expiresAt"]) <= now, "stale lease")
                    writes.append({"delete": self.db.path(old_path), "currentDocument": {"updateTime": previous.version}})
            return draft.version, writes

        version = self.db.transact(draft_snapshot)

        def stage(tx):
            require(erasure_allows_legacy_write(self.db, tx, uid), "account cleanup pending")
            c, e, membership, draft, old, image, entry, published_media, row = self.db.read(
                tx, *gates, design, lock, legacy, publication, child, catalog)
            now = self.clock()
            self.gate(uid, now, c, e, membership)
            self.draft_fields(draft, uid, slot)
            require(draft.version == version and image is None and entry is None and published_media is None and row is None,
                    "draft changed while generating")
            require(value(old).get("ticket") == ticket[1] and old.fields.get("state") == "rendering"
                    and date(old.fields["expiresAt"]) > now, "generation lease expired")
            expires = stamp(now + timedelta(minutes=15))
            private = {"ownerUid": uid, "slot": slot, "draftVersion": version, "state": "pending",
                       "media": media, "expiresAt": expires, "modelSha256": self.spec.model_sha256,
                       "recipeVersion": self.spec.version}
            return Review(receipt, design_id, expires, media), [
                self.db.write(ticket, private, exists=False),
                self.db.write(lock, {"ticket": ticket[1], "state": "pending", "expiresAt": expires},
                              version=old.version),
            ]

        try:
            rendered = self.renderer.render(recipe, expected_model_sha256=self.spec.model_sha256)
            media = self.bounded_media(rendered, recipe.mime)
            return self.db.transact(stage)
        except Exception:
            def release(tx):
                if not erasure_allows_legacy_write(self.db, tx, uid):
                    return None, []  # Account cleanup owns the lock after its fence.
                [old] = self.db.read(tx, lock)
                item = value(old)
                writes = ([{"delete": self.db.path(lock), "currentDocument": {"updateTime": old.version}}]
                          if item.get("ticket") == ticket[1] and item.get("state") == "rendering" else [])
                return None, writes
            try:
                self.db.transact(release)
            except (FirestoreError, OSError):
                pass  # A crashed worker's lease expires; do not mask the initial error.
            raise

    def preview(self, principal, *, receipt):
        uid = self.owner(principal)
        ticket = ("expertStages", self.receipt_id(receipt))

        def load(tx):
            c, e, membership, staged = self.db.read(tx, *self.gates(uid), ticket)
            now = self.clock()
            self.gate(uid, now, c, e, membership)
            item = value(staged)
            require(item.get("ownerUid") == uid and item.get("state") == "pending"
                    and date(item["expiresAt"]) > now, "receipt unavailable")
            return Review(receipt, f"{uid}_{item['slot']}", item["expiresAt"], item["media"]), []
        return self.db.transact(load, read_only=True)

    def publish(self, principal, *, receipt, reviewed_sha256, confirmed):
        uid = self.owner(principal)
        receipt_id = self.receipt_id(receipt)
        require(confirmed is True and type(reviewed_sha256) is str and SHA256.fullmatch(reviewed_sha256),
                "explicit review required")
        ticket, lock = ("expertStages", receipt_id), ("expertStageLocks", uid)

        def consume(tx):
            require(erasure_allows_legacy_write(self.db, tx, uid), "account cleanup pending")
            c, e, membership, staged, current_lock = self.db.read(tx, *self.gates(uid), ticket, lock)
            now = self.clock()
            require(active(membership, now), "receipt unavailable")
            item = value(staged)
            require(item.get("ownerUid") == uid and date(item["expiresAt"]) > now, "receipt unavailable")
            slot = item["slot"]
            design_id, design, legacy, publication, child, catalog = self.paths(uid, slot)
            if item["state"] == "consumed":
                require(digest_match(item.get("publishedSha256"), reviewed_sha256), "review changed")
                return design_id, []
            self.gate(uid, now, c, e, membership)
            require(item["state"] == "pending" and value(current_lock).get("ticket") == receipt_id
                    and digest_match(item.get("media", {}).get("sha256"), reviewed_sha256),
                    "receipt unavailable")
            draft, image, entry, existing, row = self.db.read(tx, design, legacy, publication, child, catalog)
            design_doc = self.draft_fields(draft, uid, slot)
            require(draft.version == item["draftVersion"] and image is None and entry is None and existing is None and row is None,
                    "stale draft")
            media = item["media"]
            require(digest_match(sha256(media["payload"]).hexdigest(), reviewed_sha256), "staged media changed")
            timestamp = stamp(now)
            pointer = design_doc["pointer"] | {"x": media["hotspotX"], "y": media["hotspotY"]}
            parent = design_doc | {"pointer": pointer, "status": "published", "updatedAt": timestamp}
            projection = {"createdAt": timestamp, "category": parent["category"], "status": "published",
                          "ownerUid": uid, "mime": media["mime"]}
            consumed = {"ownerUid": uid, "slot": slot, "state": "consumed",
                        "publishedSha256": reviewed_sha256, "expiresAt": stamp(now + timedelta(hours=24))}
            # One transaction: no partial media, public row, parent or receipt state.
            return design_id, [
                self.db.write(design, design_doc | {"status": "hidden", "updatedAt": timestamp}, version=draft.version),
                self.db.write(publication, parent, exists=False),
                self.db.write(child, media | {"validatedAt": timestamp}, exists=False),
                self.db.write(catalog, projection, exists=False),
                self.db.write(ticket, consumed, version=staged.version),
                {"delete": self.db.path(lock), "currentDocument": {"updateTime": current_lock.version}},
            ]

        return self.db.transact(consume)

    def hide(self, principal, *, slot, confirmed):
        """Owner retraction removes media/admin index in the same transaction."""
        uid = self.owner(principal)
        require(confirmed is True and type(slot) is int and 1 <= slot <= 10, "explicit hide required")
        design_id, _, _, publication, child, catalog = self.paths(uid, slot)

        def retract(tx):
            require(erasure_allows_legacy_write(self.db, tx, uid), "account cleanup pending")
            parent, media, row = self.db.read(tx, publication, child, catalog)
            item = value(parent)
            require(item.get("ownerUid") == uid and item.get("slot") == str(slot), "publication unavailable")
            if item.get("status") == "hidden":
                require(media is None and row is None, "publication cleanup pending")
                return design_id, []
            require(item.get("status") == "published", "publication unavailable")
            writes = [self.db.write(publication, item | {"status": "hidden", "updatedAt": stamp(self.clock())},
                                    version=parent.version)]
            for path, doc in ((child, media), (catalog, row)):
                if doc is not None:
                    writes.append({"delete": self.db.path(path), "currentDocument": {"updateTime": doc.version}})
            return design_id, writes

        return self.db.transact(retract)

    def cancel(self, principal, *, receipt):
        """Remove a private staged candidate, leaving the validated vector draft intact."""
        uid = self.owner(principal)
        receipt_id = self.receipt_id(receipt)
        ticket, lock = ("expertStages", receipt_id), ("expertStageLocks", uid)

        def remove(tx):
            require(erasure_allows_legacy_write(self.db, tx, uid), "account cleanup pending")
            staged, current_lock = self.db.read(tx, ticket, lock)
            item = value(staged)
            require(item.get("ownerUid") == uid and item.get("state") == "pending", "receipt unavailable")
            writes = [{"delete": self.db.path(ticket), "currentDocument": {"updateTime": staged.version}}]
            if value(current_lock).get("ticket") == receipt_id:
                writes.append({"delete": self.db.path(lock), "currentDocument": {"updateTime": current_lock.version}})
            return None, writes

        return self.db.transact(remove)
