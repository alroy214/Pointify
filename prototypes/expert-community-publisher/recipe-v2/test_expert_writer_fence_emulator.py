"""Actual claim/finalization functions with synthetic loopback Firestore data."""
from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import os
from types import SimpleNamespace
import unittest
from uuid import uuid4

from PIL import Image

from firestore_claim import EmulatorFirestore, claim_render
from firestore_server import fields, decode_fields
from pointify_recipe_worker import _finish
from test_validate_recipe import sample


@unittest.skipUnless(os.getenv("POINTIFY_V2_EMULATOR_PORT"), "requires disposable Firestore emulator")
class WriterFenceTests(unittest.TestCase):
    def setUp(self):
        self.db = EmulatorFirestore(int(os.environ["POINTIFY_V2_EMULATOR_PORT"]), "demo-" + uuid4().hex)
        self.uid = "fixture-owner"
        self.key = sha256(self.uid.encode()).hexdigest()
        self.job = f"expertV2TrustedJobs/{self.key}-test"
        self.review = f"expertV2PrivateReviews/{self.key}-test"
        self.marker = f"communityAccountVisibility/{self.key}"
        self.mail = f"expertRecipeRequests/{self.uid}/slots/1"
        self.utc = datetime(2026, 12, 11, 1, tzinfo=timezone.utc)
        self.account = f"expertV2QuotaAccount/2026-12-11-{self.key}"
        self.shared = "expertV2QuotaCommunity/2026-12-11"
        self.put(self.mail, {"ownerUid": self.uid})
        self.receipt = (self.db.path(self.mail), self.get(self.mail)["updateTime"])
        content = BytesIO()
        Image.new("RGBA", (18, 18), (0, 0, 0, 0)).save(content, format="PNG")
        self.sprite = SimpleNamespace(payload=content.getvalue(), hotspot_x=.5, hotspot_y=.5)

    def put(self, path, values):
        self.db.request("commit", {"writes": [
            {"update": {"name": self.db.path(path), "fields": fields(values)}},
        ]})

    def get(self, path):
        row, = self.db.request("batchGet", {"documents": [self.db.path(path)]})
        return row.get("found")

    def claim(self, job="test", **kwargs):
        args = dict(uid=self.uid, job_id=job, raw_recipe=sample(), now=self.utc,
                    verified_email=True, primary_available=True, backup_ready=False, receipt=self.receipt)
        return claim_render(self.db, **(args | kwargs))

    def finish(self, job="test"):
        return _finish(self.db, self.uid, job, "primary", 1, self.receipt, self.sprite, 0, lambda: self.utc)

    def test_missing_visible_and_hidden_preserve_private_reviews(self):
        for state in (None, "visible", "hidden"):
            with self.subTest(state=state):
                job = state or "missing"
                if state is not None:
                    self.put(self.marker, {"state": state, "revision": 2})
                self.assertIsNotNone(self.claim(job).reservation)
                self.assertEqual(self.finish(job), sha256(self.sprite.payload).hexdigest())
                review = self.get(f"expertV2PrivateReviews/{self.key}-{job}")
                self.assertEqual(decode_fields(review["fields"])["ownerUid"], self.uid)

    def test_erasing_or_malformed_marker_never_charges_or_claims(self):
        for data in ({}, {"state": 7}, {"state": "unexpected"}, {"state": "visible", "revision": -1},
                     {"state": "visible", "operation": "unexpected"}, {"state": "erasing"},
                     {"state": "erasing", "operation": "bound-operation", "expiresAt": 1}):
            with self.subTest(data=data):
                self.put(self.marker, data)
                with self.assertRaises(PermissionError):
                    self.claim()
                for path in (self.job, self.review, self.account, self.shared):
                    self.assertIsNone(self.get(path))

    def test_prior_claim_cannot_finish_after_marker_and_other_owner_can_claim(self):
        self.assertIsNotNone(self.claim().reservation)
        original_job = self.get(self.job)
        for marker in ({"state": "erasing", "operation": "bound-operation"},
                       {"state": "hidden", "revision": "wrong-type"}):
            self.put(self.marker, marker)
            with self.assertRaises(PermissionError):
                self.finish()
            with self.assertRaises(PermissionError):
                self.claim()
            self.assertEqual(self.get(self.job), original_job)
            self.assertIsNone(self.get(self.review))
        self.assertIsNotNone(self.claim("neighbor", uid="unrelated-fixture", receipt=None).reservation)
