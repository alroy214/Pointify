"""Offline transaction-contract fixture for Expert canonical publish/withdraw."""
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import json
import unittest

from firestore_server import Firestore, Timestamp, decode_fields, fields
from materialized_gallery_catalog import HEAD, PREFIX, parse_head
from publication_gateway import BASE, make_publication_wsgi

NOW = datetime(2026, 12, 20, tzinfo=timezone.utc)
VERSION = "2026-12-20T00:00:00Z"
UID = "FixtureOwner"
OWNER = sha256(UID.encode()).hexdigest()
JOB = "1" * 64
JOB_KEY = OWNER + "-" + JOB
PUBLIC = sha256(JOB_KEY.encode()).hexdigest()
REVIEWED_PNG = b"synthetic exact reviewed bytes"
DIGEST = sha256(REVIEWED_PNG).hexdigest()
TX = "test-txn"


class InMemoryFirestore(Firestore):
    def __init__(self):
        self.prefix = PREFIX
        self.records = {self.path(path): (VERSION, value) for path, value in (
            (("config", "community"), {"enabled": True, "writesEnabled": True}),
            (("config", "expertRecipeQueue"), {"enabled": True, "verifiedUsersEnabled": True}),
            (("expertV2TrustedJobs", JOB_KEY), {"owner": OWNER, "status": "ready", "reviewSha256": DIGEST}),
            (("expertV2PrivateReviews", JOB_KEY), {"ownerUid": UID, "createdAt": Timestamp(VERSION),
                "payload": REVIEWED_PNG, "sha256": DIGEST, "mime": "image/png", "hotspotX": .25, "hotspotY": .5}),
        )}
        self.trace = []
        self.reject_commit = False
        self.incomplete_head = False
        self.commits = []

    def request(self, method, suffix, body):
        assert method == "POST"
        self.trace.append(suffix)
        if suffix == ":beginTransaction":
            return {"transaction": TX}
        assert body["transaction"] == TX
        if suffix == ":rollback":
            return {}
        if suffix == ":batchGet":
            if self.incomplete_head and self.path(HEAD) in body["documents"]:
                return []
            out = []
            for name in body["documents"]:
                row = self.records.get(name)
                if row is None:
                    out.append({"missing": name, "readTime": VERSION})
                    continue
                version, data = row
                if "mask" in body:
                    data = {k: v for k, v in data.items() if k in body["mask"]["fieldPaths"]}
                out.append({"found": {"name": name, "updateTime": version, "fields": fields(data)}, "readTime": VERSION})
            return out
        assert suffix == ":commit"
        if self.reject_commit:
            raise OSError("synthetic CAS conflict")
        staged = {}
        for write in body["writes"]:
            doc = write["update"]
            name = doc["name"]
            assert name not in staged
            current = write.get("currentDocument")
            if current == {"exists": False}:
                assert name not in self.records
            elif current is not None:
                assert current == {"updateTime": self.records[name][0]}
            version = "2026-12-20T00:00:0" + str(len(self.commits) + 1) + "Z"
            staged[name] = version, decode_fields(doc["fields"])
        self.records.update(staged)
        self.commits.append(body["writes"])
        return {}


class PreviewFixture:
    def __init__(self):
        self.client = InMemoryFirestore()

    def path(self, value):
        return self.client.path(tuple(value.split("/")))

    def request(self, suffix, body):
        return self.client.request("POST", ":" + suffix, body)


class ExpertCatalogWriterTest(unittest.TestCase):
    def setUp(self):
        self.db = PreviewFixture()
        self.store = self.db.client

    def mutation(self, action, *, enabled=True, actor=UID, reviewed=DIGEST):
        app = make_publication_wsgi(self.db, lambda tok: {"uid": tok, "email_verified": True},
                                    clock=lambda: NOW, materialized_catalog=enabled)
        body = json.dumps({"confirmed": True, "reviewedSha256": reviewed}).encode() if action == "publish" else b""
        env = {"PATH_INFO": BASE + "jobs/" + JOB + "/" + action, "REQUEST_METHOD": "POST",
               "CONTENT_LENGTH": str(len(body)), "CONTENT_TYPE": "application/json",
               "HTTP_AUTHORIZATION": "Bearer " + actor, "wsgi.input": BytesIO(body)}
        status = []
        result = b"".join(app(env, lambda label, headers: status.append(int(label.split()[0]))))
        return status[0], json.loads(result)

    def test_publish_and_withdraw_dirty_head_in_actual_commit_and_noop_retries(self):
        name = self.store.path(HEAD)
        self.assertEqual(200, self.mutation("publish")[0])
        self.assertEqual([":beginTransaction", ":batchGet", ":batchGet", ":batchGet", ":commit"], self.store.trace)
        publish, = self.store.commits
        self.assertEqual(5, len(publish))
        self.assertEqual({"exists": False}, publish[-1]["currentDocument"])
        old_version, dirty = self.store.records[name]
        self.assertEqual(1, parse_head(dirty).revision)
        self.assertFalse(parse_head(dirty).ready)
        self.assertEqual(200, self.mutation("publish")[0])
        self.assertEqual(1, len(self.store.commits))
        self.assertEqual(200, self.mutation("withdraw")[0])
        self.assertEqual({"updateTime": old_version}, self.store.commits[-1][-1]["currentDocument"])
        self.assertEqual(2, parse_head(self.store.records[name][1]).revision)
        self.assertEqual({"status": "withdrawn", "ownerKey": OWNER},
                         self.store.records[self.db.path("expertV2PublicMedia/" + PUBLIC)][1])
        self.assertEqual(200, self.mutation("withdraw")[0])
        self.assertEqual(2, len(self.store.commits))

    def test_disabled_path_and_bad_input_do_not_write_head(self):
        self.assertEqual(409, self.mutation("publish", reviewed="0" * 64)[0])
        self.assertEqual(404, self.mutation("publish", actor="OtherOwner")[0])
        self.assertFalse(self.store.commits)
        self.assertEqual(200, self.mutation("publish", enabled=False)[0])
        self.assertNotIn(self.store.path(HEAD), self.store.records)
        self.assertEqual(4, len(self.store.commits[0]))

    def test_withdraw_failure_preserves_current_asset_and_dirty_marker(self):
        self.assertEqual(200, self.mutation("publish")[0])
        before = dict(self.store.records)
        self.store.reject_commit = True
        self.assertEqual(503, self.mutation("withdraw")[0])
        self.assertEqual(before, self.store.records)
        self.assertEqual(1, len(self.store.commits))

    def test_failed_read_or_commit_never_changes_any_record(self):
        initial = dict(self.store.records)
        self.store.incomplete_head = True
        self.assertEqual(503, self.mutation("publish")[0])
        self.assertEqual(initial, self.store.records)
        self.assertNotIn(":commit", self.store.trace)
        self.store.incomplete_head = False
        self.store.reject_commit = True
        self.assertEqual(503, self.mutation("publish")[0])
        self.assertEqual(initial, self.store.records)
        self.assertFalse(self.store.commits)
        self.assertEqual(":rollback", self.store.trace[-1])
