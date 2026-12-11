from datetime import datetime, timedelta, timezone
import unittest

from publication_limits import LimitReached, change_active_count, reserve_render, utc_day


def reserve(account, global_count, *, verified=True, seen=False, duplicate=False):
    return reserve_render(account, global_count, verified_email=verified,
                          logical_request_already_charged=seen, attempt_already_started=duplicate)


class LimitsTest(unittest.TestCase):
    def test_account_reaches_25_then_waits(self):
        last = reserve(24, 50)
        self.assertEqual((last.account_day, last.render_day, last.run), (25, 51, True))
        with self.assertRaises(LimitReached):
            reserve(25, 51)

    def test_global_reaches_250_and_stops_even_on_backup(self):
        last = reserve(25, 249, seen=True)
        self.assertTrue(last.run)
        self.assertEqual((last.account_day, last.render_day), (25, 250))
        with self.assertRaises(LimitReached):
            reserve(25, 250, seen=True)

    def test_same_attempt_does_not_render_again_or_increment_anything(self):
        duplicate = reserve(25, 250, seen=True, duplicate=True)
        self.assertFalse(duplicate.run)
        self.assertEqual((duplicate.account_day, duplicate.render_day), (25, 250))

    def test_active_cap_and_hiding_does_not_affect_daily_quota(self):
        self.assertEqual(change_active_count(99, was_public=False, becomes_public=True), 100)
        with self.assertRaises(LimitReached):
            change_active_count(100, was_public=False, becomes_public=True)
        self.assertEqual(change_active_count(100, was_public=True, becomes_public=True), 100)
        self.assertEqual(change_active_count(100, was_public=True, becomes_public=False), 99)
        with self.assertRaises(LimitReached):
            reserve(25, 130)

    def test_email_must_be_verified_and_counters_fail_closed(self):
        with self.assertRaises(PermissionError):
            reserve(0, 0, verified=False)
        with self.assertRaises(ValueError):
            change_active_count(0, was_public=True, becomes_public=False)
        with self.assertRaises(ValueError):
            reserve(-1, 0)

    def test_worker_day_uses_utc_not_client_timezone(self):
        ahead = timezone(timedelta(hours=2))
        self.assertEqual(utc_day(datetime(2026, 12, 11, 1, 59, tzinfo=ahead)), "2026-12-10")
        self.assertEqual(utc_day(datetime(2026, 12, 11, 2, tzinfo=ahead)), "2026-12-11")
        with self.assertRaises(ValueError):
            utc_day(datetime(2026, 12, 11))
