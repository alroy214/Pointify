"""Bounded trusted catalog. No image payload is loaded, no list can leak held rows."""
from base64 import urlsafe_b64decode, urlsafe_b64encode
from datetime import timedelta
import json
import re
from secrets import token_bytes

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from durable_publisher import CATEGORIES, active, date, stamp, utcnow, value
from expert_media_ingest import MIMES, Reject, require
from firestore_server import STAMP, Timestamp

CURSOR_CHARS = re.compile(r"[A-Za-z0-9_-]{1,512}")
AUTH_DATA = b"pointify-expert-catalog-cursor-v1"
PROJECTION = frozenset(("id", "ownerUid", "slot", "title", "description", "category",
                        "version", "pointer", "hasImage", "status", "rating", "mime"))


class PublicExpertCatalog:
    def __init__(self, db, key, clock=utcnow):
        require(type(key) is bytes and len(key) == 32, "catalog cursor key must be 32 bytes")
        self.db, self.clock = db, clock
        self.cipher = AESGCM(key)

    def encode_cursor(self, row_id, at, category):
        state = [row_id, at.value, category, stamp(self.clock() + timedelta(minutes=30)).value]
        nonce = token_bytes(12)
        data = self.cipher.encrypt(nonce, json.dumps(state, separators=(",", ":")).encode(), AUTH_DATA)
        return urlsafe_b64encode(nonce + data).decode().rstrip("=")

    def decode(self, cursor, category):
        require(type(cursor) is str and bool(CURSOR_CHARS.fullmatch(cursor)), "invalid cursor")
        try:
            raw = urlsafe_b64decode(cursor + "=" * (-len(cursor) % 4))
            require(urlsafe_b64encode(raw).decode().rstrip("=") == cursor, "invalid cursor encoding")
            row_id, at, selected, expiry = json.loads(self.cipher.decrypt(raw[:12], raw[12:], AUTH_DATA))
        except (InvalidTag, ValueError, TypeError, UnicodeError):
            raise Reject("invalid cursor") from None
        require(type(row_id) is str and 0 < len(row_id) <= 150 and type(at) is str
                and bool(STAMP.fullmatch(at)) and type(expiry) is str and bool(STAMP.fullmatch(expiry))
                and selected == category and self.clock() < date(Timestamp(expiry)), "invalid cursor")
        return Timestamp(at), row_id

    def page(self, *, limit, order="newest", category=None, cursor=None, viewer=None):
        require(type(limit) is int and 1 <= limit <= 20 and order == "newest"
                and (category is None or (type(category) is str and category in CATEGORIES)), "invalid catalog request")
        at, last = self.decode(cursor, category) if cursor is not None else (None, None)

        def read(tx):
            now = self.clock()
            c, e = self.db.read(tx, ("config", "community"), ("config", "expertMedia"))
            config, expert = value(c), value(e)
            pilots = expert.get("pilotUids", [])
            require(config.get("enabled") is True and config.get("publicReadEnabled") is True
                    and expert.get("enabled") is True and expert.get("publicReadEnabled") is True
                    and type(pilots) is list and 1 <= len(pilots) <= 10, "Expert catalog unavailable")
            if viewer is not None:
                [member] = self.db.read(tx, ("members", viewer.uid))
                require(active(member, now), "Expert catalog unavailable")
            rows = self.db.newest_expert(tx, limit, at, last)
            candidates = [(doc_id, row) for doc_id, row in rows if row.get("status") == "published"
                          and row.get("ownerUid") in pilots and row.get("mime") in MIMES
                          and (category is None or row.get("category") == category)]
            ids = [doc_id for doc_id, _ in candidates]
            parents = self.db.read(tx, *(("expertPublications", doc_id) for doc_id in ids))
            media = self.db.read(tx, *(("expertPublications", doc_id, "media", "current") for doc_id in ids),
                                 mask=["mime", "hotspotX", "hotspotY"])
            owner_uids = list(dict.fromkeys(row["ownerUid"] for _, row in candidates))
            holds = dict(zip(owner_uids, self.db.read(tx, *(("members", uid) for uid in owner_uids))))
            items = []
            for (doc_id, row), parent, child in zip(candidates, parents, media):
                p, ch = value(parent), value(child)
                # A row is only a scan hint; trust canonical title, rating, slot, etc.
                public_fields = PROJECTION - {"id", "mime"}
                if (not public_fields.issubset(p) or p["ownerUid"] != row["ownerUid"]
                        or not active(holds[p["ownerUid"]], now) or p["status"] != "published"
                        or p["hasImage"] is not False or p["category"] != row["category"]
                        or p["title"] != "Pointer " + p["slot"] or p["description"] != ""
                        or ch.get("mime") != row["mime"] or p["pointer"]["x"] != ch.get("hotspotX")
                        or p["pointer"]["y"] != ch.get("hotspotY")):
                    continue
                items.append({key: p[key] for key in public_fields} | {"id": doc_id, "mime": ch["mime"]})
            next_cursor = self.encode_cursor(rows[-1][0], rows[-1][1]["createdAt"], category) if len(rows) == limit else None
            return {"items": items, "nextCursor": next_cursor}, []

        return self.db.transact(read, read_only=True)
