"""Exact shared provider WSGI, isolated synthetic loopback Firestore only."""
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import json
import os
import unittest
from uuid import uuid4

from firestore_claim import EmulatorFirestore
from firestore_server import Timestamp, decode_fields, fields
from publication_gateway import BASE, make_publication_wsgi


@unittest.skipUnless(os.getenv("POINTIFY_V2_EMULATOR_PORT"), "isolated synthetic Firestore required")
class SharedVisibilityTests(unittest.TestCase):
    def setUp(self):
        self.db = EmulatorFirestore(int(os.environ["POINTIFY_V2_EMULATOR_PORT"]), "demo-" + uuid4().hex)
        self.uid, self.neighbor = "owner-fixture", "neighbor-fixture"
        self.a, self.b, self.legacy, self.malformed = (ch * 64 for ch in "abcd")
        self.owner, self.other = (sha256(uid.encode()).hexdigest() for uid in (self.uid, self.neighbor))
        self.marker = "communityAccountVisibility/" + self.owner
        self.image = bytes.fromhex("89504e470d0a1a0a")
        self.record = dict(status="published", payload=self.image, mime="image/png",
                           sha256=sha256(self.image).hexdigest(), hotspotX=.1, hotspotY=.2)
        self.config = dict(enabled=True, verifiedUsersEnabled=True)
        self.put("config/community", dict(enabled=True, publicReadEnabled=True, writesEnabled=True))
        self.put("config/expertRecipeQueue", self.config)
        self.app = make_publication_wsgi(
            self.db, lambda token: {"uid": token, "email_verified": True},
            clock=lambda: datetime(2026, 12, 12, 13, 1, tzinfo=timezone.utc),
        )

    def put(self, path, values):
        self.db.request("commit", {"writes": [{"update": {"name": self.db.path(path), "fields": fields(values)}}]})

    def read(self, path):
        row, = self.db.request("batchGet", {"documents": [self.db.path(path)]})
        return decode_fields(row["found"]["fields"]) if "found" in row else None

    def call(self, path, *, actor="", data=None):
        response = []
        payload = b"" if data is None else json.dumps(data).encode()
        body = b"".join(self.app({
            "PATH_INFO": BASE + path, "REQUEST_METHOD": "GET" if data is None else "POST",
            "HTTP_AUTHORIZATION": ("Bearer " + actor) if actor else "",
            "CONTENT_LENGTH": str(len(payload)), "CONTENT_TYPE": "application/json",
            "wsgi.input": BytesIO(payload),
        }, lambda status, headers: response.append((int(status.split()[0]), dict(headers)))))
        status, headers = response[0]
        self.assertEqual(headers["Cache-Control"], "no-store")
        return status, body

    def feed(self):
        status, wire = self.call("catalog")
        self.assertEqual(status, 200)
        self.assertNotIn(b"ownerKey", wire)
        return [record["id"] for record in json.loads(wire)["items"]]

    def seed_public(self):
        for key, owner in ((self.a, self.owner), (self.b, self.other), (self.malformed, 7)):
            self.put("expertV2PublicMedia/" + key, self.record | {"ownerKey": owner})
        self.put("expertV2PublicMedia/" + self.legacy, self.record)
        self.put("expertV2PublicFeed/recent", {"ids": [self.a, "e" * 64, self.b, self.legacy, self.malformed]})

    def test_direct_and_feed_hide_same_owner_restore_preserve_neighbor_legacy_and_missing(self):
        self.seed_public()
        self.assertEqual(self.feed(), [self.a, self.b, self.legacy])
        self.assertEqual(self.call("public/" + self.a), (200, self.image))
        self.put(self.marker, {"state": "hidden"})
        self.assertEqual(self.feed(), [self.b, self.legacy])
        self.assertEqual(self.call("public/" + self.a)[0], 404)
        self.assertEqual(self.call("public/" + self.b), (200, self.image))
        for state in ("erasing", 42, "anything_else"):
            self.put(self.marker, {"state": state})
            self.assertEqual(self.feed(), [self.b, self.legacy])
            self.assertEqual(self.call("public/" + self.a)[0], 404)
        self.put(self.marker, {"state": "visible"})
        self.assertEqual(self.feed(), [self.a, self.b, self.legacy])

    def test_strict_is_explicit_and_malformed_is_never_legacy(self):
        self.seed_public()
        self.assertEqual(self.call("public/" + self.legacy)[0], 200)
        self.assertEqual(self.call("public/" + self.malformed)[0], 404)
        self.put("config/expertRecipeQueue", self.config | {"requireAttributedPublicMedia": True})
        self.assertEqual(self.feed(), [self.a, self.b])
        self.assertEqual(self.call("public/" + self.legacy)[0], 404)

    def test_omitted_marker_is_not_explicit_missing_and_reads_share_snapshot(self):
        self.seed_public()
        request = self.db.request
        reads = []
        def omit(operation, body):
            rows = request(operation, body)
            if operation == "batchGet":
                reads.append(body["transaction"])
                if self.db.path(self.marker) in body["documents"]:
                    return [r for r in rows if r.get("missing") != self.db.path(self.marker)]
            return rows
        self.db.request = omit
        try:
            self.assertEqual(self.call("public/" + self.a)[0], 503)
            self.assertEqual(len(set(reads)), 1)
            reads.clear()
            self.assertEqual(self.call("catalog")[0], 503)
            self.assertEqual(len(set(reads)), 1)
        finally:
            self.db.request = request

    def test_publication_marker_and_owner_attribution_share_existing_write_transaction(self):
        job = "f" * 64
        identifier = self.owner + "-" + job
        state = "expertV2TrustedJobs/" + identifier
        review = "expertV2PrivateReviews/" + identifier
        self.put(state, dict(owner=self.owner, status="ready", reviewSha256=self.record["sha256"]))
        self.put(review, self.record | {"ownerUid": self.uid, "createdAt": Timestamp("2026-12-12T13:00:00Z")})
        body = dict(confirmed=True, reviewedSha256=self.record["sha256"])
        self.put(self.marker, {"state": "hidden"})
        self.assertEqual(self.call("jobs/" + job + "/publish", actor=self.uid, data=body)[0], 403)
        self.assertEqual(self.read(state)["status"], "ready")
        self.put(self.marker, {"state": "visible"})
        req = self.db.request
        touched = []
        def observe(operation, payload):
            if operation == "batchGet" and self.db.path(self.marker) in payload["documents"]:
                touched.append(("marker", payload["transaction"]))
            if operation == "commit":
                touched.append(("commit", payload["transaction"]))
            return req(operation, payload)
        self.db.request = observe
        try:
            status, wire = self.call("jobs/" + job + "/publish", actor=self.uid, data=body)
        finally:
            self.db.request = req
        self.assertEqual(status, 200, wire)
        self.assertEqual([item[0] for item in touched], ["marker", "commit"])
        self.assertEqual(touched[0][1], touched[1][1])
        id = json.loads(wire)["id"]
        self.assertEqual(self.read("expertV2PublicMedia/" + id)["ownerKey"], self.owner)
        self.put(self.marker, {"state": "erasing"})
        self.assertEqual(self.call("jobs/" + job + "/publish", actor=self.uid, data=body)[0], 403)
        self.assertEqual(self.call("public/" + id)[0], 404)
