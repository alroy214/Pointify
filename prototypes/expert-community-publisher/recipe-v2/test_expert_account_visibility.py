"""Trusted Expert visibility tests; no real project, account, or network access."""
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import json
import unittest

from firestore_server import Timestamp, decode_fields, fields, native_erasure_operation_path
from publication_gateway import BASE, Unavailable, _eligible_profile_avatar, _read_snapshot, make_publication_wsgi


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

    def test_profile_avatar_requires_exact_owned_live_public_png(self):
        publication_id = "a" * 64
        path = "expertV2PublicMedia/" + publication_id
        digest = self.record["sha256"]
        self.db.rows[path] = self.record | {"ownerKey": self.owner}

        def resolve(uid="local-owner", selected=digest):
            return _read_snapshot(self.db, lambda tx: _eligible_profile_avatar(
                self.db, tx, uid, publication_id, selected,
            ))

        self.assertEqual(resolve(), ("image/png", self.image))
        for uid, selected in (("other-user", digest), ("local-owner", "0" * 64)):
            with self.subTest(uid=uid, selected=selected), self.assertRaises(Unavailable):
                resolve(uid, selected)
        for override in (
            {"ownerKey": self.other}, {"ownerKey": None}, {"status": "withdrawn"},
            {"publicationVisibility": "hidden"}, {"publicationVisibility": "moderationHeld"},
            {"mime": "image/gif"}, {"payload": b"corrupted"},
        ):
            with self.subTest(override=override), self.assertRaises(Unavailable):
                self.db.rows[path] = self.record | {"ownerKey": self.owner} | override
                resolve()
        self.db.rows[path] = dict(self.record)
        with self.assertRaises(Unavailable):
            resolve()  # Legacy compatibility never applies to avatar eligibility.
        self.db.rows[path] = self.record | {"ownerKey": self.owner}
        marker = "communityAccountVisibility/" + self.owner
        for state in ("hidden", "erasing", "unknown"):
            with self.subTest(state=state), self.assertRaises(Unavailable):
                self.db.rows[marker] = {"state": state}
                resolve()
        self.db.rows[marker] = {"state": "visible"}
        operation = "/".join(native_erasure_operation_path("local-owner"))
        self.db.rows[operation] = {"state": "erasing"}
        with self.assertRaises(Unavailable):
            resolve()
        self.assertIn(operation, self.db.transaction_reads)
        del self.db.rows[operation]
        self.db.rows["config/community"]["publicReadEnabled"] = False
        with self.assertRaises(Unavailable):
            resolve()


if __name__ == "__main__":
    unittest.main()
