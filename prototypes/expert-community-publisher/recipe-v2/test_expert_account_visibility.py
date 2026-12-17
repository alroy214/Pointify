"""Trusted Expert visibility tests; no real project, account, or network access."""
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import json
import unittest

from firestore_server import Timestamp, decode_fields, fields
from publication_gateway import BASE, make_publication_wsgi


class MemoryFirestore:
    def __init__(self):
        self.rows = {
            "config/community": dict(enabled=True, publicReadEnabled=True, writesEnabled=True),
            "config/expertRecipeQueue": dict(enabled=True, pilotUids=["local-owner", "other-user"]),
        }
        self.transaction_reads = []
        self.queries = []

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
        if operation == "runQuery":
            assert body["transaction"] == "fixture-transaction"
            query = body["structuredQuery"]
            self.queries.append(query)
            assert query["from"] == [{"collectionId": "expertV2PublicMedia"}]
            mask = {field["fieldPath"] for field in query["select"]["fields"]}
            assert not mask & {"payload", "ownerUid"}
            matches = [(values["publishedAt"].value, name, values)
                       for name, values in self.rows.items()
                       if name.startswith("expertV2PublicMedia/") and "publishedAt" in values]
            matches.sort(key=lambda row: row[:2], reverse=True)
            if "startAt" in query:
                cursor = query["startAt"]
                assert cursor["before"] is False
                values = cursor["values"]
                key = values[0]["timestampValue"], values[1]["referenceValue"]
                matches = [row for row in matches if row[:2] < key]
            return [{"document": {"name": name, "fields": fields({
                k: v for k, v in values.items() if k in mask
            })}} for _, name, values in matches[:query["limit"]]] or [{"readTime": "2026-12-12T13:03:00Z"}]
        if operation == "beginTransaction":
            return {"transaction": "fixture-transaction"}
        if operation == "rollback":
            return {}
        if operation == "commit":
            for change in body["writes"]:
                update = change["update"]
                self.rows[update["name"]] = decode_fields(update["fields"])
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

    def call(self, route, *, actor="", data=None):
        status = []
        payload = b"" if data is None else json.dumps(data).encode()
        body = b"".join(self.app({
            "PATH_INFO": BASE + route, "REQUEST_METHOD": "GET" if data is None else "POST",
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
        self.assertEqual(media["publishedAt"], Timestamp("2026-12-12T13:01:00.000000Z"))
        self.assertEqual(self.call("jobs/" + job + "/publish", actor="local-owner", data=confirm)[0][0], 200)
        self.assertEqual(media, self.db.rows["expertV2PublicMedia/" + json.loads(response[1])["id"]])


    def test_gallery_catalog_is_opt_in_dated_and_preserves_existing_android_schema(self):
        a, b = "a"*64, "b"*64
        self.db.rows["expertV2PublicMedia/" + a] = self.record | {"ownerKey": self.owner}
        self.db.rows["expertV2PublicMedia/" + b] = self.record | {"ownerKey": self.other,
            "publishedAt": Timestamp("2026-12-12T13:03:00Z")}
        self.db.rows["expertV2PublicFeed/recent"] = {"ids": [a, b]}
        self.assertEqual(self.call("gallery-catalog")[0][0], 404)
        self.db.rows["config/expertRecipeQueue"]["galleryCatalogEnabled"] = True
        self.assertEqual([x["id"] for x in json.loads(self.call("gallery-catalog")[1])["items"]], [b])
        self.db.rows["expertV2PublicMedia/" + a]["publishedAt"] = Timestamp("2026-12-12T13:02:00.000000Z")
        (status, headers), payload = self.call("gallery-catalog")
        self.assertEqual((status, headers["Cache-Control"]), (200, "no-store"))
        items = json.loads(payload)["items"]
        self.assertEqual([x["id"] for x in items], [b, a])
        self.assertEqual(items[0]["publishedAt"], "2026-12-12T13:03:00.000000000Z")
        expected = {"id", "mime", "sha256", "hotspotX", "hotspotY"}
        self.assertEqual(set(items[0]), expected | {"publishedAt"})
        self.assertEqual(set(json.loads(self.call("catalog")[1])["items"][0]), expected)
        self.db.rows["communityAccountVisibility/" + self.other] = {"state": "hidden"}
        self.assertEqual([x["id"] for x in json.loads(self.call("gallery-catalog")[1])["items"]], [a])
        self.assertEqual(self.call("public/" + b)[0][0], 404)
        del self.db.rows["expertV2PublicMedia/" + a]
        self.assertEqual(json.loads(self.call("gallery-catalog")[1]), {"items": []})
        self.assertEqual(self.call("public/" + a)[0][0], 404)

    def test_gallery_reaches_older_visible_rows_missing_from_recent_index(self):
        self.db.rows["config/expertRecipeQueue"]["galleryCatalogEnabled"] = True
        self.db.rows["communityAccountVisibility/" + self.owner] = {"state": "hidden"}
        for i in range(23):
            self.db.rows[f"expertV2PublicMedia/{i:064x}"] = self.record | {
                "ownerKey": self.owner if i >= 3 else self.other,
                "publishedAt": Timestamp(f"2026-12-12T13:00:{i:02d}Z"),
            }
        self.db.rows["expertV2PublicFeed/recent"] = {"ids": []}
        status, payload = self.call("gallery-catalog")
        self.assertEqual(status[0], 200)
        self.assertEqual([x["id"] for x in json.loads(payload)["items"]], [f"{i:064x}" for i in (2, 1, 0)])
        self.assertEqual(len(self.db.queries), 2)
        self.assertIn("communityAccountVisibility/" + self.owner, self.db.transaction_reads)
        self.assertEqual(json.loads(self.call("catalog")[1]), {"items": []})

    def test_gallery_never_reports_partial_results_when_scan_budget_is_exhausted(self):
        self.db.rows["config/expertRecipeQueue"]["galleryCatalogEnabled"] = True
        self.db.rows["communityAccountVisibility/" + self.owner] = {"state": "hidden"}
        for i in range(81):
            self.db.rows[f"expertV2PublicMedia/{i:064x}"] = self.record | {
                "ownerKey": self.other if i in (0, 80) else self.owner,
                "publishedAt": Timestamp(f"2026-12-12T13:{i//60:02d}:{i%60:02d}Z"),
            }
        self.assertEqual(self.call("gallery-catalog")[0][0], 404)
        self.assertEqual(len(self.db.queries), 4)

if __name__ == "__main__":
    unittest.main()
