"""Trusted Expert visibility tests; no real project, account, or network access."""
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import json
import unittest

from firestore_server import Timestamp, decode_fields, fields, native_erasure_operation_path
from publication_gateway import BASE, make_publication_wsgi


class MemoryFirestore:
    def __init__(self):
        self.rows = {
            "config/community": dict(enabled=True, publicReadEnabled=True, writesEnabled=True),
            "config/expertRecipeQueue": dict(enabled=True, pilotUids=["local-owner", "other-user"]),
        }
        self.transaction_reads = []

    def path(self, path):
        return path

    def request(self, operation, body):
        if operation == "batchGet":
            if "transaction" in body:
                self.transaction_reads.extend(body["documents"])
            mask = body.get("mask", {}).get("fieldPaths")
            return [{"found": {"name": name, "fields": fields({
                    k: v for k, v in self.rows[name].items() if mask is None or k in mask
                })}} if name in self.rows else {"missing": name}
                    for name in body["documents"]]
        if operation == "beginTransaction":
            return {"transaction": "fixture-transaction"}
        if operation == "rollback":
            return {}
        if operation == "commit":
            for change in body["writes"]:
                update = change["update"]
                values = decode_fields(update["fields"])
                if "updateMask" in change:
                    self.rows.setdefault(update["name"], {}).update(values)
                else:
                    self.rows[update["name"]] = values
            return {}
        raise AssertionError(operation)


class ExpertAccountVisibilityTest(unittest.TestCase):
    def setUp(self):
        self.db = MemoryFirestore()
        self.owner = sha256(b"local-owner").hexdigest()
        self.other = sha256(b"other-user").hexdigest()
        self.image = bytes.fromhex("89504e470d0a1a0a")
        self.record = dict(status="published", payload=self.image, mime="image/png",
                           sha256=sha256(self.image).hexdigest(), hotspotX=.1, hotspotY=.2)
        self.app = make_publication_wsgi(
            self.db, lambda token: {"uid": token, "email_verified": True},
            clock=lambda: datetime(2026, 12, 12, 13, 1, tzinfo=timezone.utc),
        )

    def call(self, route, *, actor="", data=None, method=None):
        status = []
        payload = b"" if data is None else json.dumps(data).encode()
        body = b"".join(self.app({
            "PATH_INFO": BASE + route, "REQUEST_METHOD": method or ("GET" if data is None else "POST"),
            "HTTP_AUTHORIZATION": ("Bearer " + actor) if actor else "",
            "CONTENT_LENGTH": str(len(payload)), "CONTENT_TYPE": "application/json",
            "wsgi.input": BytesIO(payload),
        }, lambda text, headers: status.append((int(text.split()[0]), dict(headers)))))
        return status[0], body

    def test_hide_and_restore_preexisting_attributed_media_and_preserve_other_owner(self):
        a, b = "a"*64, "b"*64
        self.db.rows["expertV2PublicMedia/" + a] = self.record | {"ownerKey": self.owner}
        self.db.rows["expertV2PublicMedia/" + b] = self.record | {"ownerKey": self.other}
        self.db.rows["expertV2PublicFeed/recent"] = {"ids": [a, b]}
        self.db.rows["pointifyPrivateBackups/local-owner"] = {"test": "private"}
        self.assertEqual(self.call("public/" + a)[1], self.image)
        marker = "communityAccountVisibility/" + self.owner
        self.db.rows[marker] = {"state": "hidden"}
        self.assertEqual(self.call("public/" + a)[0][0], 404)
        self.assertEqual(self.call("public/" + b)[1], self.image)
        response = self.call("catalog")
        self.assertEqual(response[0][1]["Cache-Control"], "no-store")
        self.assertEqual([entry["id"] for entry in json.loads(response[1])["items"]], [b])
        self.assertNotIn(self.other.encode(), response[1])
        self.assertEqual(self.db.rows["pointifyPrivateBackups/local-owner"], {"test": "private"})
        self.db.rows[marker] = {"state": "visible"}
        self.assertEqual(self.call("public/" + a)[1], self.image)

    def test_unattributed_legacy_media_fails_closed_in_enforced_mode(self):
        item_id = "d"*64
        self.db.rows["expertV2PublicMedia/" + item_id] = dict(self.record)
        self.db.rows["expertV2PublicFeed/recent"] = {"ids": [item_id]}
        self.assertEqual(self.call("public/" + item_id)[0][0], 200)
        self.db.rows["config/expertRecipeQueue"]["requireAttributedPublicMedia"] = True
        self.assertEqual(self.call("public/" + item_id)[0][0], 404)
        self.assertEqual(json.loads(self.call("catalog")[1]), {"items": []})

    def test_publication_is_fenced_by_marker_in_same_transaction(self):
        job = "c"*64
        ident = self.owner + "-" + job
        job_path = "expertV2TrustedJobs/" + ident
        marker = "communityAccountVisibility/" + self.owner
        self.db.rows[job_path] = dict(owner=self.owner, status="ready", reviewSha256=self.record["sha256"])
        self.db.rows["expertV2PrivateReviews/" + ident] = self.record | {
            "ownerUid": "local-owner", "createdAt": Timestamp("2026-12-12T13:00:00Z")}
        confirm = {"confirmed": True, "reviewedSha256": self.record["sha256"]}
        self.db.rows[marker] = {"state": "erasing"}
        self.assertEqual(self.call("jobs/" + job + "/publish", actor="local-owner", data=confirm)[0][0], 403)
        self.assertIn(marker, self.db.transaction_reads)
        self.assertEqual(self.db.rows[job_path]["status"], "ready")
        self.db.rows[marker] = {"state": "visible"}
        self.assertEqual(self.call("jobs/" + job + "/publish", actor="other-user", data=confirm)[0][0], 404)
        response = self.call("jobs/" + job + "/publish", actor="local-owner", data=confirm)
        self.assertEqual(response[0][0], 200)
        media = self.db.rows["expertV2PublicMedia/" + json.loads(response[1])["id"]]
        self.assertEqual(media["ownerKey"], self.owner)

    def put_publication(self, job):
        key = self.owner + "-" + job
        media_id = sha256(key.encode()).hexdigest()
        self.db.rows["expertV2TrustedJobs/" + key] = dict(
            owner=self.owner, status="published", reviewSha256=self.record["sha256"], publicationId=media_id,
        )
        self.db.rows["expertV2PublicMedia/" + media_id] = self.record | {"ownerKey": self.owner}
        return media_id

    def test_individual_hide_and_republish_preserves_sibling_bytes_and_identity(self):
        job = "a" * 64
        first, second = self.put_publication(job), self.put_publication("b" * 64)
        self.db.rows["config/expertRecipeQueue"]["individualVisibilityEnabled"] = True
        feed = "expertV2PublicFeed/recent"
        self.db.rows[feed] = {"ids": [first, second]}
        count = "expertV2PublicationCounts/" + self.owner
        self.db.rows[count] = {"active": 2}
        base = "jobs/" + job
        expected = {"status": "published", "id": first, "individualVisibilityEnabled": True}
        self.assertEqual(json.loads(self.call(base, actor="local-owner")[1]), expected)
        self.assertEqual(self.call(base + "/hide", actor="other-user", method="POST")[0][0], 404)
        self.assertEqual(self.call(base + "/hide", actor="local-owner", method="POST")[0][0], 200)
        expected["status"] = "hidden"
        self.assertEqual(json.loads(self.call(base, actor="local-owner")[1]), expected)
        self.assertEqual(self.call("public/" + first)[0][0], 404)
        self.assertEqual(self.call("public/" + second)[1], self.image)
        self.assertEqual([item["id"] for item in json.loads(self.call("catalog")[1])["items"]], [second])
        self.assertNotIn("communityAccountVisibility/" + self.owner, self.db.rows)
        self.db.rows[feed] = {"ids": [second]}
        for _ in range(2):
            restored = self.call(base + "/republish", actor="local-owner", method="POST")
            self.assertEqual(json.loads(restored[1]), {"status": "published", "id": first})
        self.assertEqual(self.call("public/" + first)[1], self.image)
        self.assertEqual(self.db.rows[feed]["ids"], [first, second])
        self.assertEqual(self.db.rows[count]["active"], 2)

    def test_visibility_requires_flag_and_does_not_override_account_hide(self):
        job = "a" * 64
        publication = self.put_publication(job)
        path = "jobs/" + job + "/hide"
        self.assertEqual(self.call(path, actor="local-owner", method="POST")[0][0], 404)
        self.assertEqual(
            json.loads(self.call("jobs/" + job, actor="local-owner")[1]),
            {"status": "published", "id": publication},
        )
        self.db.rows["config/expertRecipeQueue"]["individualVisibilityEnabled"] = True
        self.assertEqual(self.call(path, method="POST")[0][0], 403)
        self.assertEqual(self.call(path, actor="local-owner", method="POST")[0][0], 200)
        self.db.rows["communityAccountVisibility/" + self.owner] = {"state": "hidden"}
        self.assertEqual(
            json.loads(self.call("jobs/" + job, actor="local-owner")[1]),
            {"status": "hidden", "id": publication},
        )
        self.assertEqual(self.call("jobs/" + job + "/republish", actor="local-owner", method="POST")[0][0], 403)
        self.assertEqual(self.call("public/" + publication)[0][0], 404)

    def test_visibility_is_fenced_by_native_erasure_even_if_receipt_has_no_visible_fields(self):
        job = "a" * 64
        self.put_publication(job)
        self.db.rows["config/expertRecipeQueue"]["individualVisibilityEnabled"] = True
        deletion = "/".join(native_erasure_operation_path("local-owner"))
        self.db.rows[deletion] = {"phase": "pending"}
        self.assertEqual(self.call("jobs/" + job + "/hide", actor="local-owner", method="POST")[0][0], 403)
        self.assertIn(deletion, self.db.transaction_reads)


if __name__ == "__main__":
    unittest.main()
