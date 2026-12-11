import os
import unittest
from datetime import datetime, timezone
from uuid import uuid4

from backup_routing import Route
from firestore_claim import EmulatorFirestore, claim_render
from render_lease import Provider
from test_validate_recipe import sample


@unittest.skipUnless(os.getenv("POINTIFY_V2_EMULATOR_PORT"), "isolated emulator required")
class ClaimTest(unittest.TestCase):
    def setUp(self):
        self.db = EmulatorFirestore(int(os.environ["POINTIFY_V2_EMULATOR_PORT"]), "demo-" + uuid4().hex)

    def claim(self, job_id="job", **overrides):
        args = dict(uid="local-test-owner", job_id=job_id, raw_recipe=sample(),
                    now=datetime(2026, 12, 11, tzinfo=timezone.utc),
                    verified_email=True, primary_available=True, backup_ready=False)
        return claim_render(self.db, **(args | overrides))

    def test_backup_is_sticky_and_queueing_does_not_consume_start(self):
        self.assertEqual(self.claim(primary_available=False).route, Route.BACKUP_QUEUED)
        self.assertIsNone(self.claim().reservation)
        primary = self.claim("other").reservation
        self.assertEqual((primary.account_day, primary.render_day), (2, 1))
        backup = self.claim(backup_ready=True).reservation
        self.assertIs(backup.provider, Provider.BACKUP)
        self.assertEqual((backup.account_day, backup.render_day, backup.primary_day), (2, 2, 1))

    def test_queue_admission_counts_toward_daily_account_limit(self):
        from hashlib import sha256
        from firestore_claim import _write
        from publication_limits import LimitReached

        owner = sha256(b"local-test-owner").hexdigest()
        counter = self.db.path(f"expertV2QuotaAccount/2026-12-11-{owner}")
        self.db.request("commit", {"writes": [_write(counter, requests=99)]})
        self.assertEqual(self.claim(primary_available=False).route, Route.BACKUP_QUEUED)
        with self.assertRaises(LimitReached):
            self.claim("overflow", primary_available=False)
        self.assertEqual(self.claim(backup_ready=True).reservation.account_day, 100)

    def test_duplicate_cannot_restart_or_mutate_job(self):
        self.assertIs(self.claim().reservation.provider, Provider.PRIMARY)
        self.assertIsNone(self.claim(backup_ready=True).reservation)
        with self.assertRaises(ValueError):
            self.claim(raw_recipe=sample(seed=11))
        with self.assertRaises(PermissionError):
            self.claim("unverified", verified_email=False)
        self.assertEqual(self.claim("fresh").reservation.render_day, 2)
