"""Offline native visibility route tests with exact Firestore transaction framing."""
from hashlib import sha256
from io import BytesIO
import json
import os
import unittest
from unittest.mock import patch

from account_visibility_transport import PROJECT, ROUTE
from firestore_server import Firestore, decode_fields, fields
from materialized_gallery_catalog import HEAD, parse_head
from preview_native_visibility_function import LIVE_RECEIPTS, PreviewNativeVisibilityFunction
from visibility_app_proof_demo import ISSUER

UID = "FixtureOwner"
OWNER = sha256(UID.encode()).hexdigest()
TICKET = "a" * 43
VERSION = "2026-12-20T00:00:00Z"
TX = "synthetic-tx"


class AccountCatalogFenceTest(unittest.TestCase):
    def setUp(self):
        self.patch = patch.dict(os.environ, {"FIRESTORE_EMULATOR_HOST": "", "FIREBASE_AUTH_EMULATOR_HOST": ""})
        self.patch.start()
        self.addCleanup(self.patch.stop)
        self.db = Firestore(PROJECT, oauth_token=lambda: self.fail("no token requests"))
        self.db.request = self.request
        self.now = 10
        self.writes = []
        self.reject_commit = False
        self.expire_at_head_read = False
        self.incomplete_head = False
        self.head = self.db.path(HEAD)
        self.design = self.db.path(("designs", UID + "_1"))
        self.ticket_doc = self.db.path((LIVE_RECEIPTS, sha256(("ticket:" + TICKET).encode()).hexdigest()))
        self.docs = {self.design: (VERSION, {"ownerUid": UID, "slot": "1", "status": "published"}),
                     self.db.path(("config", "expertRecipeQueue")): (VERSION, {"requireAttributedPublicMedia": True})}

    def request(self, method, path, body):
        self.assertEqual("POST", method)
        if path == ":beginTransaction":
            return {"transaction": TX}
        self.assertEqual(TX, body.get("transaction"))
        if path == ":rollback":
            return {}
        if path == ":runQuery":
            return [{"document": {"name": self.design}}]
        if path == ":batchGet":
            requested = body["documents"]
            if self.head in requested and self.incomplete_head:
                return []
            if self.head in requested and self.expire_at_head_read:
                self.now = 20
            out = []
            for name in requested:
                row = self.docs.get(name)
                if row is None:
                    out.append({"missing": name, "readTime": VERSION})
                else:
                    version, data = row
                    if "mask" in body:
                        data = {k: v for k, v in data.items() if k in body["mask"]["fieldPaths"]}
                    out.append({"found": {"name": name, "updateTime": version, "fields": fields(data)}, "readTime": VERSION})
            return out
        self.assertEqual(":commit", path)
        if self.reject_commit:
            raise OSError("synthetic stale precondition")
        staged = dict(self.docs)
        version = "2026-12-20T00:00:0" + str(len(self.writes) + 1) + "Z"
        for row in body["writes"]:
            pre = row["currentDocument"]
            if "delete" in row:
                name = row["delete"]
                self.assertEqual({"updateTime": staged[name][0]}, pre)
                del staged[name]
            else:
                name = row["update"]["name"]
                values = decode_fields(row["update"]["fields"])
                if name in staged:
                    self.assertEqual({"updateTime": staged[name][0]}, pre)
                else:
                    self.assertEqual({"exists": False}, pre)
                if "updateMask" in row:
                    patch_fields = row["updateMask"]["fieldPaths"]
                    values = {k: v for k, v in staged[name][1].items() if k not in patch_fields} | values
                staged[name] = version, values
        self.docs = staged
        self.writes.append(body["writes"])
        return {}

    def ticket(self, action, revision):
        self.docs[self.ticket_doc] = (VERSION, {"owner": OWNER, "session": sha256(b"test-bearer").hexdigest(),
            "action": action, "revision": str(revision), "expiresAt": 20})

    def change(self, hidden, revision, *, enabled=True):
        service = PreviewNativeVisibilityFunction(
            self.db, enabled=True, demo=False, materialized_catalog=enabled,
            verify_firebase_revoked_checked=lambda bearer: {"uid": UID, "sub": UID, "aud": PROJECT,
                "iss": ISSUER, "email_verified": True, "exp": 30, "iat": 1},
            verify_registered_app=lambda *_: self.fail("already-issued exact fixture ticket"),
            registered_cert_sha256="c" * 64, clock=lambda: self.now,
            admit_proof=lambda *_: self.fail("mutation must not admit a new proof"),
            prove_attribution=lambda *_: True, prove_receipt_storage_ready=lambda *_: True,
        )
        raw = json.dumps({"hidden": hidden, "expectedRevision": str(revision)}).encode("ascii")
        env = {"PATH_INFO": ROUTE, "REQUEST_METHOD": "POST", "HTTP_AUTHORIZATION": "Bearer test-bearer",
               "HTTP_X_POINTIFY_APP_PROOF": TICKET, "CONTENT_LENGTH": str(len(raw)),
               "CONTENT_TYPE": "application/json", "wsgi.input": BytesIO(raw)}
        status = []
        output = service(env, lambda code, _: status.append(int(code.split()[0])))
        return status[0], json.loads(b"".join(output))

    def test_hide_and_restore_commit_exact_ticket_visibility_and_dirty_head_together(self):
        self.ticket("hide", 0)
        self.assertEqual((200, {"hidden": True, "revision": "1"}), self.change(True, 0))
        hide, = self.writes
        self.assertEqual(5, len(hide))
        self.assertEqual(self.ticket_doc, hide[0]["delete"])
        self.assertEqual(self.head, hide[-1]["update"]["name"])
        self.assertNotIn(self.ticket_doc, self.docs)
        self.assertEqual("hidden", self.docs[self.design][1]["status"])
        self.assertEqual(1, parse_head(self.docs[self.head][1]).revision)

        self.ticket("hide", 1)
        self.assertEqual(200, self.change(True, 1)[0])
        self.assertEqual(1, len(self.writes[-1]))
        self.assertEqual(1, parse_head(self.docs[self.head][1]).revision)

        self.ticket("restore", 1)
        self.assertEqual((200, {"hidden": False, "revision": "2"}), self.change(False, 1))
        self.assertEqual("published", self.docs[self.design][1]["status"])
        self.assertEqual(2, parse_head(self.docs[self.head][1]).revision)
        self.assertNotIn("accountVisibilityHold", self.docs[self.design][1])
        self.assertEqual(403, self.change(False, 1)[0])

    def test_unmounted_default_does_not_touch_catalog(self):
        self.ticket("hide", 0)
        self.assertEqual(200, self.change(True, 0, enabled=False)[0])
        self.assertEqual(4, len(self.writes[0]))
        self.assertNotIn(self.head, self.docs)

    def test_bad_head_or_late_proof_or_conflict_leaves_every_write_uncommitted(self):
        self.ticket("hide", 0)
        original = dict(self.docs)
        for attribute, expected in (("incomplete_head", 503), ("expire_at_head_read", 409), ("reject_commit", 503)):
            with self.subTest(attribute=attribute):
                setattr(self, attribute, True)
                try:
                    self.assertEqual(expected, self.change(True, 0)[0])
                    self.assertEqual(original, self.docs)
                    self.assertFalse(self.writes)
                finally:
                    self.now = 10
                    setattr(self, attribute, False)
