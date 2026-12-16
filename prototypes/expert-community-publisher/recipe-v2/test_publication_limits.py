from datetime import datetime, timedelta, timezone
import unittest

from publication_limits import LimitReached, change_active_count, reserve_render, utc_day
from render_lease import Provider


def reserve(account, global_count, primary=0, *, verified=True, seen=False, duplicate=False,
            available=True, failover=False):
    return reserve_render(account, global_count, primary, verified_email=verified,
                          logical_request_already_charged=seen, attempt_already_started=duplicate,
                          primary_available=available, failover=failover)


class LimitsTest(unittest.TestCase):
    def test_25_primary_then_backup_up_to_100_total_per_account(self):
        last = reserve(24, 50, 50)
        self.assertEqual((last.account_day, last.render_day, last.primary_day), (25, 51, 51))
        self.assertIs(last.provider, Provider.PRIMARY)
        self.assertIs(reserve(25, 51, 51).provider, Provider.BACKUP)
        self.assertEqual(reserve(99, 200, 200).account_day, 100)
        with self.assertRaises(LimitReached):
            reserve(100, 201, 200)

    def test_200_primary_then_backup_up_to_500_total_renders(self):
        first = reserve(2, 199, 199)
        self.assertEqual(first.primary_day, 200)
        self.assertIs(first.provider, Provider.PRIMARY)
        self.assertIs(reserve(3, 200, 200).provider, Provider.BACKUP)
        last = reserve(100, 499, 200, seen=True, failover=True)
        self.assertEqual((last.account_day, last.render_day, last.primary_day), (100, 500, 200))
        with self.assertRaises(LimitReached):
            reserve(25, 500, 200, seen=True, failover=True)

    def test_outage_or_provider_monthly_budget_routes_early(self):
        last = reserve(0, 25, 20, available=False)
        self.assertEqual((last.account_day, last.render_day, last.primary_day), (1, 26, 20))
        self.assertIs(last.provider, Provider.BACKUP)

    def test_same_attempt_does_not_render_again_or_increment_anything(self):
        duplicate = reserve(100, 500, 200, seen=True, duplicate=True)
        self.assertIsNone(duplicate.provider)
        self.assertEqual((duplicate.account_day, duplicate.render_day, duplicate.primary_day),
                         (100, 500, 200))

    def test_active_cap_and_hiding_does_not_affect_daily_quota(self):
        self.assertEqual(change_active_count(99, was_public=False, becomes_public=True), 100)
        with self.assertRaises(LimitReached):
            change_active_count(100, was_public=False, becomes_public=True)
        self.assertEqual(change_active_count(100, was_public=True, becomes_public=True), 100)
        self.assertEqual(change_active_count(100, was_public=True, becomes_public=False), 99)
        with self.assertRaises(LimitReached):
            reserve(100, 130)

    def test_email_must_be_verified_and_counters_fail_closed(self):
        with self.assertRaises(PermissionError):
            reserve(0, 0, verified=False)
        with self.assertRaises(ValueError):
            change_active_count(0, was_public=True, becomes_public=False)
        with self.assertRaises(ValueError):
            reserve(-1, 0)
        with self.assertRaises(ValueError):
            reserve(0, 1, 2)

    def test_worker_day_uses_utc_not_client_timezone(self):
        ahead = timezone(timedelta(hours=2))
        self.assertEqual(utc_day(datetime(2026, 12, 11, 1, 59, tzinfo=ahead)), "2026-12-10")
        self.assertEqual(utc_day(datetime(2026, 12, 11, 2, tzinfo=ahead)), "2026-12-11")
        with self.assertRaises(ValueError):
            utc_day(datetime(2026, 12, 11))
