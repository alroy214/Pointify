"""Offline tests for bounded source proof orchestration; no real records or network."""
from dataclasses import replace
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import expert_public_share_source as share
from firebase_library_transport_scope import allows_catalog_operation
from test_expert_public_share_projection import fixture, PUBLISHED, VERSION


class FakeDB:
    prefix = share.PREFIX
    catalog_snapshot = True
    read_deadline = 100

    def __init__(self, publication_id):
        self.publication_id = publication_id
        self.calls = []
        self.raw = [{"readTime": VERSION, "found": {
            "name": self.path((share.COLLECTION, publication_id)),
            "createTime": PUBLISHED, "updateTime": VERSION,
            "fields": {"status": {"stringValue": "published"},
                       "visibility": {"stringValue": "visible"},
                       "mime": {"stringValue": "image/png"},
                       "ownerKey": {"stringValue": "c" * 64},
                       "publishedAt": {"timestampValue": PUBLISHED}},
        }}]
        # Exact existing source schema field (not an app visibility flag).
        self.raw[0]["found"]["fields"]["publicationVisibility"] = self.raw[0]["found"]["fields"].pop("visibility")
        self.community = SimpleNamespace(fields={"enabled": True, "publicReadEnabled": True})
        self.gallery = SimpleNamespace(fields={"enabled": True})

    def path(self, parts):
        return self.prefix + "/" + "/".join(parts)

    def request(self, method, suffix, body):
        if not allows_catalog_operation(method, suffix, body):
            raise AssertionError("not in original scope")
        if suffix != ":batchGet" or body != {
                "documents": [self.path((share.COLLECTION, self.publication_id))], "transaction": "tx",
                "mask": {"fieldPaths": list(share.FIELDS)}}:
            raise AssertionError("unexpected exact source read")
        self.calls.append("exact")
        return self.raw

    def read(self, tx, *paths, **kwargs):
        if tx != "tx" or paths != (("config", "community"), ("config", "communityGallery")) or kwargs != {
                "mask": ["enabled", "publicReadEnabled"], "require_complete": True}:
            raise AssertionError("unexpected policy read")
        self.calls.append("policy")
        return self.community, self.gallery

    def transact(self, callback, *, read_only=False):
        if read_only is not True:
            raise AssertionError("read-only transaction required")
        self.calls.append("transaction")
        value, writes = callback("tx")
        if writes != []:
            raise AssertionError("unexpected writes")
        return value


class ExpertShareSourceTest(unittest.TestCase):
    def setUp(self):
        self.source, self.readback, self.row, self.receipt = fixture()
        self.db = FakeDB(self.source.publication_id)
        self.factory = Mock(return_value=self.db)
        self.guest = Mock(return_value=self.source.png)
        self.exact = SimpleNamespace(png=self.source.png, profile=self.source.profile,
                                     png_sha256=self.source.digest, stem=self.receipt.stem)

    def read(self, **kwargs):
        return share.read_current_expert_source(self.factory, self.guest,
                                               self.source.publication_id, self.source.digest, **kwargs)

    def test_default_off_and_bad_selectors_are_inert(self):
        self.assertIsNone(self.read())
        self.assertIsNone(share.read_current_expert_source(self.factory, self.guest, "../bad",
                                                           self.source.digest, enabled=True))
        self.factory.assert_not_called()
        self.guest.assert_not_called()

    def test_exact_read_only_source_uses_existing_owner_and_writer_guards(self):
        with patch.object(share, "_current_public_row", return_value=True) as owner, \
                patch.object(share, "_exact_expert", return_value=self.exact) as writer:
            result = self.read(enabled=True)
        self.assertEqual(result, self.source)
        self.assertEqual(self.db.calls, ["transaction", "policy", "exact"])
        self.assertEqual(self.guest.call_count, 2)
        args, kwargs = owner.call_args
        self.assertEqual(args[:3], (self.db, "tx", share.COLLECTION))
        self.assertEqual(args[3].created_at, PUBLISHED)
        self.assertEqual(args[3].version, VERSION)
        self.assertEqual(args[4], {})
        self.assertEqual(kwargs, {"exact_expert_media_later": True})
        writer.assert_called_once()
        self.assertEqual(writer.call_args.args[3], self.source.publication_id)

    def test_missing_scope_hidden_and_unattested_row_fail_closed(self):
        for kind in ("scope", "policy", "hidden", "no-create", "wrong-name", "missing", "extra-field"):
            with self.subTest(kind=kind), patch.object(share, "_current_public_row") as owner, \
                    patch.object(share, "_exact_expert") as writer:
                db = FakeDB(self.source.publication_id)
                if kind == "scope":
                    db.catalog_snapshot = False
                elif kind == "policy":
                    db.gallery.fields["enabled"] = False
                elif kind == "hidden":
                    db.raw[0]["found"]["fields"]["publicationVisibility"] = {"stringValue": "hidden"}
                elif kind == "no-create":
                    del db.raw[0]["found"]["createTime"]
                elif kind == "wrong-name":
                    db.raw[0]["found"]["name"] += "f"
                elif kind == "missing":
                    db.raw = [{"missing": db.path((share.COLLECTION, db.publication_id)), "readTime": VERSION}]
                else:
                    db.raw[0]["found"]["fields"]["private"] = {"stringValue": "deny"}
                self.factory.return_value = db
                self.assertIsNone(self.read(enabled=True))
                owner.assert_not_called()
                writer.assert_not_called()

    def test_owner_denial_and_guest_changes_fail_closed(self):
        with patch.object(share, "_current_public_row", return_value=False), \
                patch.object(share, "_exact_expert") as writer:
            self.assertIsNone(self.read(enabled=True))
            writer.assert_not_called()
        with patch.object(share, "_current_public_row", return_value=True), \
                patch.object(share, "_exact_expert", side_effect=share.InvalidAsset()):
            self.assertIsNone(self.read(enabled=True))
        self.guest.side_effect = [self.source.png, b"changed"]
        with patch.object(share, "_current_public_row", return_value=True), \
                patch.object(share, "_exact_expert", return_value=self.exact):
            self.assertIsNone(self.read(enabled=True))

    def test_bracketed_share_readback_and_revocation(self):
        current = Mock(return_value=self.source)
        public = Mock(return_value=(self.readback, self.row, self.readback.detail))
        self.assertIsNone(share.prove_current_share_link(self.source.publication_id, self.source.digest,
                                                         current, public))
        current.assert_not_called()
        public.assert_not_called()
        link = share.prove_current_share_link(self.source.publication_id, self.source.digest, current,
                                              public, enabled=True, expected_key=self.receipt.key())
        self.assertTrue(link.endswith("/" + self.receipt.key()))
        self.assertEqual(current.call_count, 2)
        public.assert_called_once_with(self.receipt.stem)
        for stale in (None, replace(self.source, visible=False),
                      replace(self.source, version="2026-01-01T00:00:02.000000000Z")):
            current.side_effect = [self.source, stale]
            self.assertIsNone(share.prove_current_share_link(self.source.publication_id, self.source.digest,
                                                             current, public, enabled=True))
        current.side_effect = None
        current.return_value = self.source
        public.return_value = (self.readback, self.row, b"not independently matching")
        self.assertIsNone(share.prove_current_share_link(self.source.publication_id, self.source.digest,
                                                         current, public, enabled=True))


if __name__ == "__main__":
    unittest.main()
