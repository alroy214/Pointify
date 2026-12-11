import os
import unittest
from datetime import datetime, timedelta, timezone
from uuid import uuid4

from firestore_claim import EmulatorFirestore, claim_render
from read_recipe_slot import claim_owned_recipe_slot, read_owned_recipe_slot
from render_lease import Provider
from test_validate_recipe import sample


@unittest.skipUnless(os.getenv("POINTIFY_V2_EMULATOR_PORT"), "isolated emulator required")
class RecipeSlotTest(unittest.TestCase):
    def setUp(self):
        port = int(os.environ["POINTIFY_V2_EMULATOR_PORT"])
        self.db = EmulatorFirestore(port, "demo-" + uuid4().hex)
        self.uid = "local-test-owner"
        self.now = datetime(2026, 12, 11, tzinfo=timezone.utc)
        self.path = self.db.path(f"expertRecipeRequests/{self.uid}/slots/1")

    def store(self, recipe=None, owner=None, offset=0):
        def field(value):
            if type(value) is int:
                return {"integerValue": str(value)}
            if type(value) is list:
                return {"arrayValue": {"values": [field(n) for n in value]}}
            return {"stringValue": value}

        created = self.now - timedelta(seconds=offset)
        document = {"name": self.path, "fields": {
            "ownerUid": {"stringValue": owner or self.uid},
            "createdAt": {"timestampValue": created.isoformat()},
            "recipe": {"mapValue": {"fields": {k: field(v) for k, v in (recipe or sample()).items()}}},
        }}
        self.db.request("commit", {"writes": [{"update": document}]})

    def claim(self):
        return claim_owned_recipe_slot(self.db, uid=self.uid, slot=1, now=self.now,
                                       verified_email=True, primary_available=True, backup_ready=False)

    def test_exact_recipe_reaches_worker_and_retry_is_idempotent(self):
        self.store(sample(), offset=1)
        job, recipe, result = self.claim()
        self.assertEqual(recipe, sample())
        self.assertIs(result.reservation.provider, Provider.PRIMARY)
        duplicate_job, _, duplicate = self.claim()
        self.assertEqual(duplicate_job, job)
        self.assertIsNone(duplicate.reservation)
        self.store(sample(seed=123), offset=2)
        replacement_job, _, replacement = self.claim()
        self.assertNotEqual(replacement_job, job)
        self.assertEqual(replacement.reservation.render_day, 2)

    def test_worker_rejects_non_numeric_and_other_owners(self):
        self.store(sample() | {"model": "unrecognized"})
        with self.assertRaises(ValueError):
            self.claim()
        self.store(owner="another-account")
        with self.assertRaises(PermissionError):
            self.claim()

    def test_worker_cannot_admit_changed_receipt(self):
        self.store(offset=1)
        job, recipe, receipt = read_owned_recipe_slot(self.db, self.uid, 1, self.now)
        self.store(sample(seed=56), offset=2)
        with self.assertRaises(ValueError):
            claim_render(self.db, uid=self.uid, job_id=job, raw_recipe=recipe, now=self.now,
                         verified_email=True, primary_available=True, backup_ready=False, receipt=receipt)
