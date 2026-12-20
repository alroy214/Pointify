"""Reuse the exact #434 fake publisher contract; no HTTP or Firebase."""
from dataclasses import replace
from hashlib import sha256
import unittest

from firebase_gallery_vector import Unavailable
from firebase_library_source_snapshot import COLLECTIONS, PrivateCatalogRow
from firestore_server import Document
from regular_firestore_contract import render_observed_regular, resolve_regular_links
from regular_library_projection import project_current_regular
from test_regular_firestore_contract import FakeTrustedSnapshot, GENERATION, NONCE, UID, VERSION, fresh, initial
from test_regular_commit_prepare import fixture_render

TX = "review-one"
DESIGN = UID + "_1"
ALIAS = "a" * 32
HANDLE = "lunar_otter_1234"


class Fixture(FakeTrustedSnapshot):
    def read(self, transaction, *paths, require_complete, mask=None):
        out = super().read(transaction, *paths, require_complete=require_complete)
        if mask is None:
            return out
        return [None if doc is None else Document(doc.version, {k: doc.fields[k] for k in mask if k in doc.fields})
                for doc in out]

    def __init__(self):
        super().__init__()
        self.rows["config", "communityGallery"] = Document(VERSION, {"enabled": True})
        cfg = self.rows["config", "community"].fields
        self.rows["config", "community"] = Document(VERSION, cfg | {"publicCreatorSplitEnabled": True})
        prepared = render_observed_regular(initial(self), render_png=fixture_render, enabled=True)
        writes = fresh(self, prepared)
        links = resolve_regular_links(DESIGN, GENERATION, NONCE, VERSION)
        from firestore_server import decode_fields
        for path, command in zip((links.final, links.pointer, links.png), writes, strict=True):
            self.rows[path] = Document(VERSION, decode_fields(command["update"]["fields"]))
        self.png_path = links.png
        self.seen.clear()

    def public_alias(self, uid=UID, generation=GENERATION):
        items = ["b" * 32]
        self.rows["publicCreatorIndexBindings", ALIAS] = Document(VERSION, {
            "schema": 1, "uid": uid, "generation": generation, "vectorMarker": False,
            "ownerMarker": False, "items": items,
        })
        self.rows["publicCreatorProfiles", ALIAS] = Document(VERSION, {
            "alias": ALIAS, "name": "@" + HANDLE, "items": items,
        })
        self.rows["profiles", UID] = Document(VERSION, {"handle": HANDLE, "displayName": HANDLE})

    def scan_row(self):
        return PrivateCatalogRow(self.path(("designs", DESIGN)), VERSION, VERSION, VERSION,
                                 {key: self.source[key] for key in COLLECTIONS["designs"][1] if key in self.source})


class RegularLibraryProjectionTests(unittest.TestCase):
    def test_exact_verified_png_and_alias_share_one_transaction(self):
        db = Fixture()
        db.public_alias()
        result = project_current_regular(db, TX, db.scan_row(), alias_hint=ALIAS, enabled=True)
        self.assertEqual({TX}, {tx for tx, _ in db.seen})
        self.assertEqual(db.rows[db.png_path].fields["png"], result.png)
        self.assertEqual(ALIAS, result.creator_alias)
        self.assertEqual(result.stem, result.creator_row()[2])
        self.assertEqual(sha256(result.png).hexdigest(), result.library_entry()["pngDigest"])
        for private in (UID, NONCE, str(GENERATION)):
            self.assertNotIn(private, str(result.library_entry()))

    def test_not_enrolled_no_alias_and_no_creator_lookup(self):
        db = Fixture()
        result = project_current_regular(db, TX, db.scan_row(), enabled=True)
        self.assertIsNone(result.creator_alias)
        with self.assertRaises(Unavailable):
            result.creator_row()
        self.assertFalse(any(path[0] == "publicCreatorIndexBindings" for _, paths in db.seen for path in paths))

    def test_mismatch_cannot_leak_partial_projection(self):
        for owner, generation in (("different_fixture", GENERATION), (UID, GENERATION + 1)):
            db = Fixture()
            db.public_alias(owner, generation)
            with self.assertRaises(Unavailable):
                project_current_regular(db, TX, db.scan_row(), alias_hint=ALIAS, enabled=True)
        db = Fixture()
        with self.assertRaises(Unavailable):
            project_current_regular(db, TX, replace(db.scan_row(), version=VERSION.replace("123", "124")), enabled=True)
        db.rows["communityVectorOwnerVisibility", UID] = Document(VERSION, {"state": "hidden"})
        with self.assertRaises(Unavailable):
            project_current_regular(db, TX, db.scan_row(), enabled=True)
        db = Fixture()
        png = db.rows[db.png_path]
        db.rows[db.png_path] = Document(VERSION, png.fields | {"png": b"wrong fixture"})
        with self.assertRaises(Unavailable):
            project_current_regular(db, TX, db.scan_row(), enabled=True)

    def test_default_off_never_reads(self):
        db = Fixture()
        with self.assertRaises(Unavailable):
            project_current_regular(db, TX, db.scan_row())
        self.assertEqual([], db.seen)
