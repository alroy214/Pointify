"""Offline transaction-contract fixture for Expert canonical publish/withdraw."""
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import json
import unittest

from firestore_server import Firestore, Timestamp, decode_fields, fields
from publication_gateway import BASE, _expert_delivery_path, make_publication_wsgi
from regular_gallery_dispatch import WORKFLOW, make_regular_gallery_dispatch
PREFIX = "projects/pointify-community-preview/databases/(default)/documents"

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
            if self.incomplete_head and self.path(_expert_delivery_path(PUBLIC)) in body["documents"]:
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
            saved = decode_fields(doc["fields"])
            if "updateTransforms" in write:
                assert write["updateTransforms"] == [{"fieldPath": "publishedAt", "setToServerValue": "REQUEST_TIME"}]
                saved["publishedAt"] = Timestamp(version)
            staged[name] = version, saved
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


class ExpertGalleryWakeTest(unittest.TestCase):
    def setUp(self):
        self.db = PreviewFixture()
        self.store = self.db.client
        self.wakes = []
        self.accept = True
        self.name = self.store.path(_expert_delivery_path(PUBLIC))
        self.media = self.db.path("expertV2PublicMedia/" + PUBLIC)

    def send(self, event):
        state = self.store.records[self.media][1]["status"]
        row = self.store.records[self.name][1]
        self.assertEqual(("pending", "retired" if state == "withdrawn" else "current"),
                         (row["state"], row["visibility"]))
        selector = sha256(("pointify-expert-gallery-wake-v1\n" + PUBLIC).encode()).hexdigest()
        self.assertEqual({"kind": "expert-event", "stableId": selector}, event)
        self.wakes.append(state)
        return self.accept

    def mutation(self, action, *, enabled=True, actor=UID, reviewed=DIGEST):
        app = make_publication_wsgi(self.db, lambda tok: {"uid": tok, "email_verified": True},
                                    clock=lambda: NOW, post_commit_dispatch=self.send if enabled else None)
        body = json.dumps({"confirmed": True, "reviewedSha256": reviewed}).encode() if action == "publish" else b""
        env = {"PATH_INFO": BASE + "jobs/" + JOB + "/" + action, "REQUEST_METHOD": "POST",
               "CONTENT_LENGTH": str(len(body)), "CONTENT_TYPE": "application/json",
               "HTTP_AUTHORIZATION": "Bearer " + actor, "wsgi.input": BytesIO(body)}
        status = []
        result = b"".join(app(env, lambda label, headers: status.append(int(label.split()[0]))))
        return status[0], json.loads(result)

    def test_publish_and_withdraw_wake_only_after_matching_new_canonical_commit(self):
        self.assertEqual(200, self.mutation("publish")[0])
        self.assertEqual(self.name, self.store.commits[0][-1]["update"]["name"])
        self.assertEqual(5, len(self.store.commits[0]))
        self.assertEqual(Timestamp(self.store.records[self.media][0]), self.store.records[self.media][1]["publishedAt"])
        self.assertEqual("accepted", self.store.records[self.name][1]["state"])
        self.assertEqual(200, self.mutation("publish")[0])
        self.assertEqual(["published"], self.wakes)
        self.assertEqual(200, self.mutation("withdraw")[0])
        self.assertEqual({"status": "withdrawn", "ownerKey": OWNER}, self.store.records[self.media][1])
        self.assertEqual(self.name, self.store.commits[2][-1]["update"]["name"])
        self.assertEqual("accepted", self.store.records[self.name][1]["state"])
        self.assertEqual(200, self.mutation("withdraw")[0])
        self.assertEqual(["published", "withdrawn"], self.wakes)

    def test_no_wake_on_denied_failed_or_disabled_canonical_writes(self):
        self.assertEqual(409, self.mutation("publish", reviewed="0" * 64)[0])
        self.assertEqual(404, self.mutation("publish", actor="OtherOwner")[0])
        self.store.reject_commit = True
        self.assertEqual(503, self.mutation("publish")[0])
        self.assertFalse(self.wakes)
        self.assertNotIn(self.name, self.store.records)
        self.assertNotIn(self.media, self.store.records)
        self.store.reject_commit = False
        self.assertEqual(200, self.mutation("publish", enabled=False)[0])
        self.assertNotIn(self.name, self.store.records)
        self.assertEqual(200, self.mutation("publish")[0])  # no invented historical wake
        self.assertFalse(self.wakes)

    def test_pending_receipt_can_retry_only_the_latest_transition(self):
        self.accept = False
        self.assertEqual(200, self.mutation("publish")[0])
        self.assertEqual("pending", self.store.records[self.name][1]["state"])
        self.accept = True
        self.assertEqual(200, self.mutation("withdraw")[0])
        self.assertEqual(["published", "withdrawn"], self.wakes)
        self.assertEqual("retired", self.store.records[self.name][1]["visibility"])
        self.assertEqual(200, self.mutation("withdraw")[0])
        self.assertEqual(["published", "withdrawn"], self.wakes)

    def test_reviewed_sender_pins_expert_kind_workflow_and_opaque_input(self):
        class Accepted:
            status = 204
            def __enter__(self):
                return self
            def __exit__(self, *_):
                pass

        requests = []
        def request(req, timeout):
            requests.append((req.full_url, req.get_method(), timeout, json.loads(req.data)))
            return Accepted()

        sender = make_regular_gallery_dispatch(lambda: "fixture_token_only_123456", open_request=request,
                                               event_kind="expert-event")
        self.assertFalse(sender({"kind": "regular", "stableId": "a" * 64}))
        self.assertFalse(sender({"kind": "expert-event", "stableId": "f" * 64, "source": UID}))
        self.assertTrue(sender({"kind": "expert-event", "stableId": "f" * 64}))
        self.assertEqual([(WORKFLOW, "POST", 4, {"ref": "main", "inputs": {
            "gallery_kind": "expert-event", "gallery_operation": "f" * 64,
        }})], requests)
