"""Offline transaction-contract fixture for Expert canonical publish/withdraw."""
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import json
import unittest
from unittest.mock import patch

from firestore_server import Firestore, Timestamp, decode_fields, fields
from publication_gateway import BASE, _expert_delivery_path, _expert_visibility_receipt_path, make_publication_wsgi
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
            (("expertV2TrustedJobs", JOB_KEY), {"owner": OWNER, "status": "ready", "reviewSha256": DIGEST, "provider": "backup", "generation": 2}),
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
        # Owner status starts with a plain read, then reads visibility in a snapshot.
        if suffix == ":batchGet" and "transaction" not in body:
            assert all(name in self.records for name in body["documents"])
        else:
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
            version = f"2026-12-20T00:00:{len(self.commits) + 1:02d}Z"
            saved = decode_fields(doc["fields"])
            if "updateMask" in write:
                saved = self.records.get(name, (VERSION, {}))[1] | saved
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
        public = self.store.records[self.media][1]
        expected = "retired" if state == "withdrawn" else (
            "hidden" if public.get("publicationVisibility") == "hidden" else "current"
        )
        self.assertEqual(("pending", expected),
                         (row["state"], row["visibility"]))
        selector = sha256(("pointify-expert-gallery-wake-v1\n" + PUBLIC).encode()).hexdigest()
        self.assertEqual({"kind": "expert-event", "stableId": selector}, event)
        self.wakes.append(state)
        return self.accept

    def mutation(self, action, *, enabled=True, actor=UID, reviewed=DIGEST, explicit_gate=False):
        kwargs = {"individual_visibility_enabled": True} if explicit_gate else {}
        app = make_publication_wsgi(self.db, lambda tok: {"uid": tok, "email_verified": True},
                                    clock=lambda: NOW, post_commit_dispatch=self.send if enabled else None,
                                    **kwargs)
        body = json.dumps({"confirmed": True, "reviewedSha256": reviewed}).encode() if action == "publish" else b""
        path = BASE + "jobs/" + JOB
        env = {"PATH_INFO": path + ("/" + action if action else ""),
               "REQUEST_METHOD": "POST" if action else "GET",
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

    def test_visibility_uses_independent_default_off_gate_and_requires_sender(self):
        self.assertEqual(200, self.mutation("publish")[0])
        config = self.db.path("config/expertRecipeQueue")
        self.store.records[config][1]["individualVisibilityEnabled"] = True
        before = len(self.store.commits)
        self.assertEqual((200, {"status": "published", "id": PUBLIC}), self.mutation(""))
        self.assertEqual(404, self.mutation("hide")[0])
        self.assertEqual(404, self.mutation("republish")[0])
        self.assertEqual((200, {"status": "published", "id": PUBLIC}),
                         self.mutation("", explicit_gate=True, enabled=False))
        self.assertEqual(404, self.mutation("hide", explicit_gate=True, enabled=False)[0])
        self.assertEqual(before, len(self.store.commits))
        self.assertEqual(["published"], self.wakes)
        self.assertEqual((200, {"status": "published", "id": PUBLIC, "individualVisibilityEnabled": True}),
                         self.mutation("", explicit_gate=True))

    def test_exact_render_service_and_event_writer_are_required(self):
        from render_wsgi import _EXPERT_VISIBILITY_RUNTIME, _PREVIEW_RENDER, _reviewed_expert_visibility
        accepted = _PREVIEW_RENDER | {_EXPERT_VISIBILITY_RUNTIME: "1"}
        self.assertTrue(_reviewed_expert_visibility(accepted, True, True))
        for env, preview, writer in (
            (_PREVIEW_RENDER, True, True), (accepted, False, True), (accepted, True, False),
            (accepted | {"RENDER_SERVICE_ID": "other"}, True, True),
            (accepted | {_EXPERT_VISIBILITY_RUNTIME: "01"}, True, True),
        ):
            with self.subTest(preview=preview, writer=writer, env=env):
                self.assertFalse(_reviewed_expert_visibility(env, preview, writer))

    def test_hide_restore_keeps_same_original_and_latest_commit_wakes(self):
        from firestore_server import native_erasure_operation_path
        self.assertEqual(200, self.mutation("publish")[0])
        original = self.store.records[self.media][1].copy()
        self.assertEqual(404, self.mutation("hide", explicit_gate=True)[0])
        config = self.db.path("config/expertRecipeQueue")
        self.store.records[config][1]["individualVisibilityEnabled"] = True
        sibling = self.db.path("expertV2PublicMedia/" + "a" * 64)
        self.store.records[sibling] = (VERSION, original.copy())
        self.assertEqual(404, self.mutation("hide", explicit_gate=True, actor="OtherOwner")[0])
        self.assertEqual((200, {"status": "hidden", "id": PUBLIC}), self.mutation("hide", explicit_gate=True))
        self.assertEqual(original | {"publicationVisibility": "hidden"}, self.store.records[self.media][1])
        self.assertEqual("hidden", self.store.records[self.name][1]["visibility"])
        self.assertEqual(2, len(self.wakes))
        self.assertEqual((200, {"status": "hidden", "id": PUBLIC}), self.mutation(""))
        self.assertEqual(200, self.mutation("hide", explicit_gate=True)[0])
        self.assertEqual(2, len(self.wakes))
        erasure = self.store.path(native_erasure_operation_path(UID))
        self.store.records[erasure] = (VERSION, {"phase": "pending"})
        self.assertEqual(403, self.mutation("republish", explicit_gate=True)[0])
        del self.store.records[erasure]
        self.assertEqual((200, {"status": "published", "id": PUBLIC}), self.mutation("republish", explicit_gate=True))
        self.assertEqual(original | {"publicationVisibility": "visible"}, self.store.records[self.media][1])
        self.assertEqual(original, self.store.records[sibling][1])
        self.assertEqual("current", self.store.records[self.name][1]["visibility"])
        self.assertEqual(3, len(self.wakes))
        self.assertEqual(200, self.mutation("hide", explicit_gate=True)[0])
        self.assertEqual(200, self.mutation("withdraw")[0])
        self.assertEqual("retired", self.store.records[self.name][1]["visibility"])

    def test_owner_visibility_receipt_is_immutable_and_atomic(self):
        self.assertEqual(200, self.mutation("publish")[0])
        self.store.records[self.db.path("config/expertRecipeQueue")][1]["individualVisibilityEnabled"] = True
        self.store.records[self.db.path("config/community")][1]["publicReadEnabled"] = True
        account = self.db.path("communityAccountErasureAccountGenerations/" + UID)
        profile = self.db.path("profiles/" + UID)
        self.store.records[account] = (VERSION, {"createdAtMs": 1740000000000})
        self.store.records[profile] = (VERSION, {})
        before = self.store.records.copy()
        previous_version = before[self.media][0]
        job = self.db.path("expertV2TrustedJobs/" + JOB_KEY)
        trusted_version = before[job][0]
        self.store.records[job] = (trusted_version, before[job][1] | {"generation": True})
        self.assertNotEqual(200, self.mutation("hide", explicit_gate=True)[0])
        self.store.records[job] = before[job]
        self.store.reject_commit = True
        self.assertNotEqual(200, self.mutation("hide", explicit_gate=True)[0])
        self.assertEqual(before, self.store.records)
        self.assertEqual(1, len(self.wakes))
        self.store.reject_commit = False
        first_random = "a" * 64
        first_wake = sha256(("pointify-expert-owner-visibility-wake-v1\n" + first_random).encode()).hexdigest()
        first_path = self.store.path(_expert_visibility_receipt_path(first_wake))
        with patch("publication_gateway.token_hex", return_value=first_random):
            self.assertEqual(200, self.mutation("hide", explicit_gate=True)[0])
            first = self.store.records[first_path]
            batch = self.store.commits[-2]
            self.assertEqual(self.media, batch[0]["update"]["name"])
            self.assertEqual({"updateTime": previous_version}, batch[0]["currentDocument"])
            self.assertEqual(first_path, batch[-1]["update"]["name"])
            self.assertEqual({"exists": False}, batch[-1]["currentDocument"])
            self.assertEqual(self.store.records[self.media][0], first[0])
            self.assertEqual({"schema": 2, "publication": PUBLIC, "trustedJob": JOB_KEY, "accountGeneration": 1740000000000,
                              "provider": "backup", "generation": 2,
                              "trustedJobVersion": trusted_version, "previousMediaVersion": previous_version,
                              "previous": "visible", "next": "hidden", "operation": "hide"}, first[1])
            from expert_visibility_receipt_reader import (
                RECEIPT_ROUTE, ReceiptUnavailable, make_event_visibility_receipt_reader,
                read_current_expert_visibility_receipt,
            )
            proof = {"schema": 1, "wake": first_wake, "operation": "hide"}
            self.assertEqual(proof, read_current_expert_visibility_receipt(self.store, first_wake))
            old_account = self.store.records[account]
            self.store.records[account] = (VERSION, {"createdAtMs": 1740000000001})
            with self.assertRaises(ReceiptUnavailable):
                read_current_expert_visibility_receipt(self.store, first_wake)
            self.store.records[account] = old_account
            from firestore_server import native_erasure_operation_path
            _, erasure_key = native_erasure_operation_path(UID)
            fence = self.store.path(("communityAccountErasureOwnerFences", erasure_key.upper()))
            self.store.records[fence] = (VERSION, {})
            with self.assertRaises(ReceiptUnavailable):
                read_current_expert_visibility_receipt(self.store, first_wake)
            del self.store.records[fence]

            def request(app, token="event-writer"):
                codes = []
                payload = b"".join(app({"PATH_INFO": RECEIPT_ROUTE + first_wake, "REQUEST_METHOD": "GET",
                                        "HTTP_AUTHORIZATION": token}, lambda status, _: codes.append(status)))
                return codes[0], json.loads(payload)

            with patch("regular_gallery_github_library.verify_library_event_writer",
                       side_effect=lambda raw, _, trusted_app_actor_id: (
                           raw == "event-writer" and trusted_app_actor_id == "371642217")):
                self.assertEqual("404 Not Found", request(make_event_visibility_receipt_reader(
                    lambda: self.store, None, actor_id="371642217"))[0])
                app = make_event_visibility_receipt_reader(lambda: self.store, None, enabled=True, actor_id="371642217")
                self.assertEqual("403 Forbidden", request(app, token="manual-writer")[0])
                self.assertEqual(("200 OK", proof), request(app))
            same = self.store.records.copy()
            self.assertEqual(200, self.mutation("hide", explicit_gate=True)[0])
            self.assertNotEqual(200, self.mutation("republish", explicit_gate=True)[0])
            self.assertEqual(same, self.store.records)
        with patch("publication_gateway.token_hex", return_value="b" * 64):
            self.assertEqual(200, self.mutation("republish", explicit_gate=True)[0])
        found = [row for key, row in self.store.records.items()
                 if "/expertGalleryVisibilityOperationReceipts/" in key and key != first_path]
        self.assertEqual(1, len(found))
        self.assertEqual({"previousMediaVersion": first[0], "previous": "hidden", "next": "visible",
                          "operation": "republish"},
                         {k: found[0][1][k] for k in ("previousMediaVersion", "previous", "next", "operation")})
        self.assertEqual(first, self.store.records[first_path])
        with self.assertRaises(ReceiptUnavailable):
            read_current_expert_visibility_receipt(self.store, first_wake)
        self.assertEqual(3, len(self.wakes))

