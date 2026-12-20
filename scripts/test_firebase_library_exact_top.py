"""Synthetic complete Firestore snapshot, exact artifact and retirement tests."""
import json
from base64 import b64decode
from hashlib import sha256
from io import BytesIO
import unittest

from PIL import Image

from firebase_gallery_catalog import Unavailable
from firebase_library_exact_top import LibraryCoverageUnavailable, review_exact_public_library, review_exact_public_top_three
from firebase_library_source_snapshot import COLLECTIONS, PREFIX, allows_library_query
from firestore_server import Document, Firestore, Timestamp, decode_fields, fields
from regular_firestore_contract import (
    VerifiedRegularOwner, observe_regular_first_publication, prepare_regular_first_writes, render_observed_regular,
)

UID = "SyntheticOwner"
OWNER = sha256(UID.encode()).hexdigest()
GEN = 1_740_000_000_000
CREATED = "2026-01-01T00:00:00Z"
CUTOFF = "2026-01-02T00:00:00Z"
TX = "fixture-read-only"


def date(second):
    return f"2026-01-01T00:00:{second:02d}Z"


def image(size, position):
    frame = Image.new("RGBA", (size, size))
    frame.putpixel((position, position), (255, 255, 255, 255))
    stream = BytesIO()
    frame.save(stream, format="PNG")
    return stream.getvalue()


class Store:
    prefix = PREFIX
    path = Firestore.path
    write = Firestore.write

    def __init__(self):
        self.rows = {
            ("config", "community"): Document(CREATED, {
                "enabled": True, "publicReadEnabled": True, "writesEnabled": True,
            }),
            ("config", "communityGallery"): Document(CREATED, {"enabled": True}),
            ("communityAccountErasureAccountGenerations", UID): Document(CREATED, {"createdAtMs": GEN}),
        }
        self.jobs = {}
        self.read_transactions = 0
        self.terminal = set()

    def insert_regular(self, slot, when, raw):
        stamp = Timestamp(when)
        nonce = str(slot) * 64
        design = UID + "_" + str(slot)
        head = {"schema": 1, "operationId": nonce, "committedAt": stamp}
        self.rows[("designs", design)] = Document(when, {
            "ownerUid": UID, "slot": str(slot), "status": "published", "version": 1, "hasImage": False,
            "publishedAt": stamp, "updatedAt": stamp, "createdAt": Timestamp(CREATED),
            "pointer": {"shape": "Arrow", "fill": -1, "outline": -16777216, "size": 24,
                        "stroke": 1, "opacity": .9, "x": .25, "y": .3},
        })
        self.rows[("regularGalleryHeads", design)] = Document(when, head)
        self.rows[("regularGalleryOperations", nonce)] = Document(when, head | {"designId": design, "action": "publish"})
        actor = VerifiedRegularOwner(UID, 1760000000, True)
        inputs = {"slot": slot, "candidate_nonce": nonce, "enabled": True}
        snapshot = observe_regular_first_publication(self, TX, actor, **inputs)
        rendered = render_observed_regular(snapshot, render_png=lambda *a, **k: raw, enabled=True)
        writes = prepare_regular_first_writes(self, TX, actor, rendered, stable_slot_candidate=str(slot + 5) * 64, **inputs)
        for write in writes:
            assert write["currentDocument"] == {"exists": False}
            document = write["update"]
            name = tuple(document["name"].split("/documents/", 1)[1].split("/", 1))
            assert name not in self.rows
            self.rows[name] = Document(date(59), decode_fields(document["fields"]))

    def insert_expert(self, index, when, raw):
        job = OWNER + "-fixture" + str(index)
        ident = sha256(job.encode()).hexdigest()
        self.jobs[ident] = (job, {"status": "published", "owner": OWNER, "publicationId": ident})
        self.rows[("expertV2PrivateReviews", job)] = Document(when, {"ownerUid": UID})
        key = "expertV2PublicMedia", ident
        self.rows[key] = Document(when, {
            "status": "published", "ownerKey": OWNER, "publishedAt": Timestamp(when),
            "mime": "image/png", "hotspotX": .25, "hotspotY": .5, "publicationVisibility": "visible",
            "payload": raw, "sha256": sha256(raw).hexdigest(),
        })
        return key

    def read(self, tx, *paths, mask=None, require_complete):
        assert tx == TX and require_complete
        rows = [self.rows.get(path) for path in paths]
        return [row if row is None or mask is None
                else Document(row.version, {k: v for k, v in row.fields.items() if k in mask}) for row in rows]

    def request(self, method, suffix, body):
        assert (method, suffix, body["transaction"]) == ("POST", ":runQuery", TX)
        query = body["structuredQuery"]
        collection = query["from"][0]["collectionId"]
        if collection == "expertV2TrustedJobs":
            ident = query["where"]["fieldFilter"]["value"]["stringValue"]
            job, value = self.jobs[ident]
            return [{"readTime": CUTOFF, "document": {"name": self.path((collection, job)), "fields": fields(value)}}]
        assert allows_library_query(body)
        selected = set(COLLECTIONS[collection][1])
        after = query.get("startAt", {"values": [{"referenceValue": ""}]})["values"][0]["referenceValue"]
        found = [
            {"readTime": CUTOFF, "document": {"name": self.path(key), "createTime": CREATED,
              "updateTime": row.version, "fields": fields({k: v for k, v in row.fields.items() if k in selected})}}
            for key, row in sorted(self.rows.items()) if key[0] == collection
            and row.fields["status"] == "published" and self.path(key) > after
        ]
        if not found:
            self.terminal.add(collection)
            return [{"readTime": CUTOFF}]
        return found

    def transact(self, callback, *, read_only):
        assert read_only is True
        self.read_transactions += 1
        value, writes = callback(TX)
        assert writes == []
        return value


def populated():
    db = Store()
    r1, r2 = image(100, 4), image(100, 5)
    e1, e2 = image(42, 10), image(72, 12)
    db.insert_regular(1, date(20), r1)
    db.insert_regular(2, date(10), r2)
    first = db.insert_expert(1, date(30), e1)
    second = db.insert_expert(2, date(15), e2)
    return db, first, second, (e1, r1, e2, r2)


def run(db):
    return review_exact_public_top_three(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)


class ExactTopTest(unittest.TestCase):
    def test_mixed_rank_terminal_proof_and_verbatim_png(self):
        db, _, _, expected = populated()
        rows = run(db)
        self.assertEqual(1, db.read_transactions)
        self.assertEqual(set(COLLECTIONS), db.terminal)
        self.assertEqual(["expert", "vector", "expert"], [row.kind for row in rows])
        self.assertEqual(["30", "20", "15"], [row.published_at[17:19] for row in rows])
        self.assertEqual(expected[:3], tuple(row.png for row in rows))
        self.assertEqual(expected[0], b64decode(json.loads(rows[0].profile)["image"], validate=True))
        self.assertEqual(42, Image.open(BytesIO(rows[0].png)).width)  # never resized
        stored = [row.fields["profile"] for key, row in db.rows.items() if key[0] == "regularGalleryCanonicalProfile"]
        self.assertTrue(any(rows[1].profile is value for value in stored))
        self.assertTrue(all(UID not in row.stem for row in rows))

    def test_full_library_uses_one_complete_mixed_witness_and_exact_payloads(self):
        db, first, _, expected = populated()
        regular, expert, payloads = review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)
        self.assertEqual(1, db.read_transactions)
        self.assertEqual(set(COLLECTIONS), db.terminal)
        self.assertTrue(regular["complete"] and expert["complete"])
        self.assertEqual(regular["revision"], expert["revision"])
        self.assertEqual(8, len(payloads))
        for index, entry in enumerate(expert["rows"]):
            stem = entry["row"]["stem"]
            png, profile = payloads[stem + ".png"], payloads[stem + ".pointify"]
            self.assertEqual(expected[index * 2], png)
            self.assertEqual(png, b64decode(json.loads(profile)["image"], validate=True))
            self.assertEqual(entry["pngDigest"], sha256(png).hexdigest())
            self.assertEqual(entry["profileDigest"], sha256(profile).hexdigest())
        for index, entry in enumerate(regular["rows"]):
            stem = entry["row"]["stem"]
            self.assertEqual(expected[index * 2 + 1], payloads[stem + ".png"])
            self.assertNotIn(UID, json.dumps(entry))
        row = db.rows[first]
        db.rows[first] = Document(date(59), row.fields | {"publicationVisibility": "hidden"})
        next_regular, next_expert, next_payloads = review_exact_public_library(
            db, cutoff=CUTOFF, enabled=True, clock=lambda: 0,
        )
        self.assertEqual(6, len(next_payloads))
        self.assertEqual(1, len(next_expert["rows"]))
        self.assertNotEqual(regular["revision"], next_regular["revision"])

    def test_full_library_rejects_missing_older_canonical_profile(self):
        db, _, _, expected = populated()
        oldest, = (key[1] for key, value in db.rows.items() if key[0] == "regularGalleryCanonicalPng"
                   and value.fields["png"] == expected[-1])
        del db.rows[("regularGalleryCanonicalProfile", oldest)]
        self.assertEqual(3, len(run(db)))
        with self.assertRaisesRegex(LibraryCoverageUnavailable, "^regular-canonical-proof-unavailable$"):
            review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)

        db, _, _, _ = populated()
        key = ("designs", UID + "_2")
        marker = db.rows[key]
        unstamped = dict(marker.fields)
        del unstamped["publishedAt"]
        db.rows[key] = Document(marker.version, unstamped)
        with self.assertRaisesRegex(LibraryCoverageUnavailable, "^vector-missing-published-at$"):
            review_exact_public_library(db, cutoff=CUTOFF, enabled=True, clock=lambda: 0)

    def test_proven_hidden_refills_from_next_exact_eligible_item(self):
        db, first, _, expected = populated()
        row = db.rows[first]
        db.rows[first] = Document(date(59), row.fields | {"publicationVisibility": "hidden"})
        rows = run(db)
        self.assertEqual(expected[1:], tuple(row.png for row in rows))
        self.assertEqual(["vector", "expert", "vector"], [row.kind for row in rows])

    def test_missing_or_wrong_winning_expert_bytes_fail_not_skip(self):
        for corrupt in (None, b"not the saved PNG"):
            db, first, _, _ = populated()
            row = db.rows[first]
            changed = dict(row.fields)
            if corrupt is None:
                changed.pop("payload")
            else:
                changed["payload"] = corrupt
            db.rows[first] = Document(row.version, changed)
            with self.assertRaises(Unavailable):
                run(db)
            self.assertEqual(1, db.read_transactions)

    def test_missing_saved_regular_profile_and_unknown_date_fail_closed(self):
        db, _, _, expected = populated()
        winner, = (key[1] for key, value in db.rows.items() if key[0] == "regularGalleryCanonicalPng"
                   and value.fields["png"] == expected[1])
        del db.rows[("regularGalleryCanonicalProfile", winner)]
        with self.assertRaises(Unavailable):
            run(db)
        db, _, _, _ = populated()
        key = "designs", UID + "_2"
        marker = db.rows[key]
        unstamped = dict(marker.fields)
        unstamped.pop("publishedAt")
        db.rows[key] = Document(marker.version, unstamped)
        with self.assertRaises(Unavailable):
            run(db)


if __name__ == "__main__":
    unittest.main()
