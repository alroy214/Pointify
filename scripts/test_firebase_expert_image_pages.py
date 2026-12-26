"""No network: atomic Preview image pagination and canonical source contract."""
from hashlib import sha256
from types import SimpleNamespace
from unittest import TestCase
from unittest.mock import patch

import firebase_expert_image_pages as pages
from firebase_gallery_catalog import Unavailable
from firestore_server import Timestamp


class ExactImagePagesTest(TestCase):
    def setUp(self):
        self.source = "a" * 64
        self.uid = "fixture_owner"
        self.key = sha256(self.uid.encode()).hexdigest()
        self.data = pages.PNG + b"synthetic-payload"
        self.digest = sha256(self.data).hexdigest()
        self.stamp = Timestamp("2026-12-21T12:00:00Z")
        self.opaque = pages.token("expert", self.source, self.stamp.value)
        self.repo = {}
        self.writes = None
        self.read_only = None
        old = [f"{n:064x}" for n in range(25)]
        rev, manifest = pages.plan_pages(old)
        self.put(pages.CURRENT, {"enabled": True, "expertImagePageRevision": rev, "unrelated": True})
        for key, page in manifest.items():
            self.put((pages.PAGES, key), page)
            self.put((pages.RECEIPTS, key), {"revision": rev, "page": page})
        self.put((pages.BINDINGS, old[0]), {"publishedAt": Timestamp("2026-12-20T12:00:00Z")})
        self.put(("communityAccountErasureAccountGenerations", self.uid), {"createdAtMs": 1})
        self.put(("expertV2PublicMedia", self.source), {
            "ownerKey": self.key, "status": "published", "publishedAt": self.stamp,
            "mime": "image/png", "sha256": self.digest, "payload": self.data, "hotspotX": 0, "hotspotY": 0,
            "publicArtworkTitle": "Fixture artwork", "publicCreatorHandle": "@pixel_otter_0260",
            "publicCreditGeneration": 1,
        })
        self.db = SimpleNamespace(prefix=pages.PREFIX, read=self.read, write=self.write, transact=self.transact)

    def put(self, path, fields):
        self.repo[path] = SimpleNamespace(fields=fields, version="fixed-version")

    def read(self, tx, *paths, require_complete):
        self.assertIs(tx, self)
        self.assertTrue(require_complete)
        return [self.repo.get(path) for path in paths]

    def write(self, path, fields, **preconditions):
        return {"fixturePath": path, "fixtureFields": fields, **preconditions}

    def transact(self, callback, *, read_only):
        self.read_only = read_only
        result, writes = callback(self)
        self.writes = writes
        return result

    def run_projector(self, apply=False):
        with patch.object(pages, "resolve_expert_owner", return_value=self.uid) as prove:
            result = pages.add_verified_expert_png(self.db, self.source, self.digest, apply=apply)
            prove.assert_called_once_with(self.db, self, self.source, self.key, require_complete=True)
            return result

    def test_exact_publish_adds_original_and_rolls_into_second_page_in_one_batch(self):
        result = self.run_projector()
        self.assertTrue(self.read_only)
        self.assertEqual(self.writes, [])
        self.assertEqual(result, {"changed": True, "count": 26})
        self.assertEqual(self.run_projector(apply=True), result)
        self.assertFalse(self.read_only)
        by_path = {write["fixturePath"]: write for write in self.writes}
        latest = by_path[(pages.PAGES, "latest")]["fixtureFields"]
        self.assertEqual(latest["ids"][0], self.opaque)
        self.assertEqual(len(latest["ids"]), 25)
        self.assertEqual(len(by_path[(pages.PAGES, latest["next"])]["fixtureFields"]["ids"]), 1)
        self.assertEqual(by_path[(pages.ASSETS, self.opaque)]["fixtureFields"]["payload"], self.data)
        self.assertFalse(by_path[(pages.ASSETS, self.opaque)]["exists"])
        credit = by_path[("communityGalleryExpertCredits", self.opaque)]
        self.assertEqual(credit["fixtureFields"]["title"], "Fixture artwork")
        self.assertEqual(credit["fixtureFields"]["sha256"], self.digest)
        self.assertFalse(credit["exists"])
        config = by_path[pages.CURRENT]
        self.assertEqual(config["version"], "fixed-version")
        self.assertEqual(config["updateMask"], {"fieldPaths": ["expertImagePageRevision"]})
        self.assertEqual(by_path[(pages.RECEIPTS, latest["next"])]["fixtureFields"]["revision"],
                         config["fixtureFields"]["expertImagePageRevision"])
        for row in self.writes:
            path, fields = row["fixturePath"], row["fixtureFields"]
            self.put(path, self.repo[path].fields | fields if path == pages.CURRENT else fields)
        self.assertEqual(self.run_projector(apply=True), {"changed": False, "count": 26})
        self.assertEqual(self.writes, [])

    def test_no_writes_for_bad_revision_hidden_or_erased_owner(self):
        key = (pages.RECEIPTS, "latest")
        receipt = self.repo[key].fields
        self.put(key, receipt | {"revision": "f" * 64})
        with self.assertRaises(Unavailable):
            self.run_projector(apply=True)
        self.put(key, receipt)
        source = ("expertV2PublicMedia", self.source)
        original = self.repo[source].fields
        self.put(source, original | {"publicationVisibility": "hidden"})
        with self.assertRaises(Unavailable):
            self.run_projector(apply=True)
        self.put(source, original)
        self.put(("communityAccountErasureOwnerFences", pages.native_erasure_operation_path(self.uid)[1].upper()),
                 {"state": "pending"})
        with self.assertRaises(Unavailable):
            self.run_projector(apply=True)
        self.assertIsNone(self.writes)

    def install_existing_projection(self):
        self.run_projector(apply=True)
        for row in self.writes:
            path, fields = row["fixturePath"], row["fixtureFields"]
            self.put(path, self.repo[path].fields | fields if path == pages.CURRENT else fields)
        return SimpleNamespace(publication=self.source, prior_sha256=self.digest, owner_generation=1,
                               validate=lambda uid: (self.key, "fixture-job"))

    def test_same_record_replacement_preserves_membership_creator_and_hidden_state(self):
        binding = self.install_existing_projection()
        source_path = ("expertV2PublicMedia", self.source)
        revised = pages.PNG + b"new-synthetic-payload"
        digest = sha256(revised).hexdigest()
        for visibility in ("visible", "hidden"):
            old = self.repo[source_path].fields | {"publicationVisibility": visibility, "emojiCount": 8}
            self.put(source_path, old)
            new = old | {"payload": revised, "sha256": digest}
            with patch.object(pages, "resolve_expert_owner", return_value=self.uid):
                writes = pages.plan_replace_verified_expert_image(self.db, self, uid=self.uid,
                                binding=binding, old_public=old, new_public=new)
            by_path = {row["fixturePath"]: row for row in writes}
            self.assertEqual(set(by_path), {(pages.ASSETS, self.opaque), ("communityGalleryExpertCredits", self.opaque)})
            self.assertEqual(by_path[(pages.ASSETS, self.opaque)]["fixtureFields"], {"payload": revised, "sha256": digest})
            self.assertEqual(by_path[(pages.ASSETS, self.opaque)]["version"], "fixed-version")
            self.assertEqual(by_path[(pages.ASSETS, self.opaque)]["updateMask"], {"fieldPaths": ["payload", "sha256"]})
            self.assertEqual(by_path[("communityGalleryExpertCredits", self.opaque)]["fixtureFields"], {"sha256": digest})

    def test_projection_replace_rejects_format_transition_partial_asset_and_wrong_credit(self):
        binding = self.install_existing_projection()
        old = self.repo[("expertV2PublicMedia", self.source)].fields
        payload = pages.PNG + b"new-synthetic-payload"
        new = old | {"payload": payload, "sha256": sha256(payload).hexdigest()}
        with patch.object(pages, "resolve_expert_owner", return_value=self.uid):
            with self.assertRaises(Unavailable):
                pages.plan_replace_verified_expert_image(self.db, self, uid=self.uid, binding=binding,
                                  old_public=old, new_public=new | {"mime": "image/gif"})
            asset_path = (pages.ASSETS, self.opaque)
            asset = self.repo.pop(asset_path)
            with self.assertRaises(Unavailable):
                pages.plan_replace_verified_expert_image(self.db, self, uid=self.uid, binding=binding,
                                  old_public=old, new_public=new)
            self.repo[asset_path] = asset
            credit_path = ("communityGalleryExpertCredits", self.opaque)
            self.put(credit_path, self.repo[credit_path].fields | {"sha256": "f" * 64})
            with self.assertRaises(Unavailable):
                pages.plan_replace_verified_expert_image(self.db, self, uid=self.uid, binding=binding,
                                  old_public=old, new_public=new)
