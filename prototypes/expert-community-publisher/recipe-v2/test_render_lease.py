from datetime import datetime, timedelta, timezone
import unittest

from render_lease import Provider, RenderJob, claim, commit_result


class LeaseTest(unittest.TestCase):
    now = datetime(2026, 12, 11, tzinfo=timezone.utc)

    def test_backup_does_not_race_healthy_primary(self):
        self.assertIsNone(claim(RenderJob(), Provider.BACKUP, self.now))
        held = claim(RenderJob(), Provider.PRIMARY, self.now)
        self.assertIsNone(claim(held, Provider.BACKUP, self.now + timedelta(seconds=1)))
        self.assertIsNone(claim(held, Provider.PRIMARY, self.now + timedelta(seconds=1)))

    def test_late_primary_cannot_overwrite_backup(self):
        held = claim(RenderJob(), Provider.PRIMARY, self.now)
        timeout = self.now + timedelta(minutes=3)
        fallback = claim(held, Provider.BACKUP, timeout)
        self.assertEqual(fallback.lease.generation, 2)
        self.assertIsNone(commit_result(fallback, held.lease, timeout))
        complete = commit_result(fallback, fallback.lease, timeout)
        self.assertTrue(complete.completed)
        self.assertIsNone(commit_result(complete, fallback.lease, timeout))
        self.assertIsNone(claim(complete, Provider.BACKUP, timeout + timedelta(minutes=3)))

    def test_known_quota_exhaustion_can_route_directly_to_backup(self):
        backup = claim(RenderJob(), Provider.BACKUP, self.now, primary_unavailable=True)
        self.assertEqual(backup.lease.provider, Provider.BACKUP)
        self.assertIsNone(claim(backup, Provider.PRIMARY, self.now + timedelta(minutes=3)))
        self.assertIsNone(claim(backup, Provider.BACKUP, self.now + timedelta(minutes=3)))
