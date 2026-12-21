"""Disposable expert page producer uses real canonical ownership/PNG fixture checks."""
from hashlib import sha256
import unittest

import firebase_expert_image_pages as subject
from firebase_gallery_catalog import Unavailable
from firebase_gallery_projection import token
from firestore_server import Document, Timestamp
from test_firebase_library_exact_top import Store, CUTOFF, CREATED, TX, GEN, UID, date, image


class Memory(Store):
    def __init__(self):
        super().__init__()
        self.commits = []
        self.read_modes = []

    def transact(self, callback, *, read_only):
        self.read_modes.append(read_only)
        self.read_transactions += 1
        outcome, writes = callback(TX)
        if writes:
            assert not read_only
            self.commits.append(writes)
        return outcome


def fixture(n):
    db = Memory()
    guest = {}
    for index in range(1, n + 1):
        when, png = date(index), image(100, index)
        _, key = db.insert_expert(index, when, png)
        opaque = token("expert", key, when)
        fields = {"schema": 1, "publicationId": key, "mime": "image/png",
                  "sha256": sha256(png).hexdigest(), "payload": png,
                  "hotspotX": .25, "hotspotY": .5}
        db.rows[subject.ASSETS, opaque] = Document(CREATED, fields)
        db.rows[subject.ASSET_BINDINGS, opaque] = Document(CREATED, {
            "schema": 1, "ownerUid": UID, "generation": GEN, "sourceId": key,
            "publishedAt": Timestamp(when), "visibility": {"vector": False, "owner": False, "expert": False},
            "guestAssetReadEnabled": True,
        })
        guest[opaque] = (CREATED, fields)
    return db, guest


class ExpertPageProducerTest(unittest.TestCase):
    def test_dry_run_then_atomic_activation_and_26th_cursor(self):
        db, guest = fixture(26)
        read = lambda opaque, **_: guest[opaque]
        plan = subject.reconcile_expert_image_pages(db, cutoff=CUTOFF, guest_read=read)
        self.assertEqual({"eligible": 26, "pages": 2, "applied": False}, plan)
        self.assertEqual([], db.commits)
        self.assertEqual([True, True], db.read_modes)
        subject.reconcile_expert_image_pages(db, cutoff=CUTOFF, guest_read=read, apply=True)
        self.assertEqual([True, True, True, False], db.read_modes)
        writes, = db.commits
        self.assertEqual(len(writes), 5)
        self.assertTrue(all(write["currentDocument"] == {"exists": False} for write in writes[:4]))
        activation = writes[-1]
        self.assertEqual({"fieldPaths": ["expertImagePageRevision"]}, activation["updateMask"])
        self.assertEqual({"updateTime": CREATED}, activation["currentDocument"])
        latest = writes[0]["update"]["fields"]
        self.assertEqual(len(latest["ids"]["arrayValue"]["values"]), 25)
        self.assertEqual(len(writes[2]["update"]["fields"]["ids"]["arrayValue"]["values"]), 1)

    def test_missing_asset_mismatched_guest_and_changed_current_do_not_write(self):
        for fault in ("no-guest", "no-original", "no-seal", "wrong-current", "stale-asset"):
            with self.subTest(fault=fault):
                db, guest = fixture(2)
                first = next(iter(guest))
                if fault == "no-original":
                    del db.rows[subject.ASSETS, first]
                if fault == "no-seal":
                    del db.rows[subject.ASSET_BINDINGS, first]
                if fault == "stale-asset":
                    when, old = guest[first]
                    guest[first] = (when, old | {"sha256": "0"*64})
                def read(opaque, **_):
                    if fault == "no-guest":
                        raise Unavailable()
                    if fault == "wrong-current":
                        db.rows[subject.GALLERY] = Document(date(50), {"enabled": True})
                    return guest[opaque]
                with self.assertRaises(Unavailable):
                    subject.reconcile_expert_image_pages(db, cutoff=CUTOFF, guest_read=read, apply=True)
                self.assertEqual([], db.commits)
