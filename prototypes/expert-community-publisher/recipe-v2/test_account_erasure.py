"""Deterministic fake account erasure tests; no Firebase project or credentials."""
from dataclasses import replace
import unittest

from account_erasure import (
    DATA_PHASES, FRESH_SECONDS, MAX_FAILURES, PAGE_SIZE, PREVIEW, Lease, Page, Phase,
    Progress, Rejected, Verification, VerifiedIdentity, advance, start,
)


class FakeOperations:
    def __init__(self):
        self.jobs = {}
        self.receipts = set()
        self.serial = 0
        self.fail_save = False

    def begin(self, key, uid):
        if key not in self.jobs and key not in self.receipts:
            self.jobs[key] = [uid, Progress(), None, 0]

    def claim(self, key, now, lease_seconds):
        if key not in self.jobs:
            return None
        uid, progress, current, expiry = self.jobs[key]
        if progress.blocked or progress.not_before > now or current and expiry > now:
            return None
        self.serial += 1
        token = f"lease-{self.serial}"
        self.jobs[key][2:] = [token, now + lease_seconds]
        return Lease(key, token, uid, progress)

    def save(self, lease, progress):
        rec = self.jobs[lease.key]
        if rec[2] != lease.token or self.fail_save:
            return False
        rec[1:] = [progress, None, 0]
        return True

    def complete(self, lease):
        if self.jobs[lease.key][2] != lease.token:
            return False
        self.jobs.pop(lease.key)
        self.receipts.add(lease.key)
        return True


class FakeCleanup:
    def __init__(self):
        self.by_owner = {
            name: {phase: set(range(PAGE_SIZE + 2)) for phase in DATA_PHASES}
            for name in ("fixture-owner", "fixture-neighbor")
        }
        self.auth = set(self.by_owner)
        self.fenced = set()
        self.events = []
        self.fence_allowed = True
        self.verify_dirty = False
        self.dropped_auth_ack = True
        self.stale_cursor = False

    def fence(self, lease):
        if self.fence_allowed:
            self.fenced.add(lease.owner_uid)
        self.events.append(Phase.FENCE)
        return self.fence_allowed

    def erase_page(self, lease, phase, cursor, limit):
        if lease.owner_uid not in self.fenced or limit > PAGE_SIZE:
            raise AssertionError("no fence or invalid page")
        self.events.append(phase)
        found = self.by_owner[lease.owner_uid][phase]
        page = sorted(i for i in found if cursor is None or i > int(cursor))[:limit]
        found.difference_update(page)
        if self.stale_cursor:
            return Page(cursor if cursor is not None else "5", 1)
        return Page(str(page[-1]) if len(page) == limit else None, len(page))

    def verify_page(self, lease, cursor, limit):
        self.events.append(Phase.VERIFY)
        position = int(cursor) if cursor else 0
        values = list(self.by_owner[lease.owner_uid].values())
        dirty = self.verify_dirty or bool(values[position])
        return Verification(Page(str(position + 1) if position + 1 < len(values) else None, 1), dirty)

    def remove_auth(self, lease):
        self.events.append(Phase.AUTH)
        self.auth.discard(lease.owner_uid)
        if self.dropped_auth_ack:
            self.dropped_auth_ack = False
            raise TimeoutError("fake lost acknowledgement")

    def auth_absent(self, lease):
        return lease.owner_uid not in self.auth


class ErasureTest(unittest.TestCase):
    def setUp(self):
        self.store = FakeOperations()
        self.cleanup = FakeCleanup()
        self.identity = VerifiedIdentity("fixture-owner", PREVIEW, True, 1000)

    def begin(self):
        return start(self.store, self.identity, confirm=True, now=1000)

    def drive(self, key, now=1000):
        for tick in range(now, now + 500):
            result = advance(self.store, self.cleanup, key, tick)
            if result in ("complete", "blocked"):
                return result
        self.fail("erasure did not finish or stop")

    def test_start_validates_exact_project_fresh_identity_and_explicit_consent(self):
        for bad in (replace(self.identity, project="not-preview"),
                    replace(self.identity, auth_at=1000-FRESH_SECONDS-1),
                    replace(self.identity, email_verified=False),
                    replace(self.identity, auth_at=1001)):
            with self.assertRaises(Rejected):
                start(self.store, bad, confirm=True, now=1000)
        with self.assertRaises(Rejected):
            start(self.store, self.identity, confirm=False, now=1000)
        self.assertEqual(self.store.jobs, {})
        first = self.begin()
        self.assertEqual(self.begin(), first)
        self.assertEqual(len(self.store.jobs), 1)

    def test_idempotent_pages_keep_neighbors_and_remove_auth_only_after_verification(self):
        key = self.begin()
        self.assertEqual(advance(self.store, self.cleanup, key, 1000), "advanced")
        self.store.fail_save = True
        self.assertEqual(advance(self.store, self.cleanup, key, 1001), "lease_lost")
        self.assertEqual(advance(self.store, self.cleanup, key, 1002), "idle")
        self.store.fail_save = False
        self.assertEqual(self.drive(key, now=1122), "complete")
        self.assertEqual(self.cleanup.events[0], Phase.FENCE)
        self.assertEqual(self.cleanup.events[-1], Phase.AUTH)
        self.assertEqual(self.cleanup.events.count(Phase.AUTH), 1)
        self.assertEqual(self.cleanup.events.count(Phase.VERIFY), len(DATA_PHASES))
        self.assertFalse(any(self.cleanup.by_owner["fixture-owner"].values()))
        self.assertTrue(all(len(v) == PAGE_SIZE+2 for v in self.cleanup.by_owner["fixture-neighbor"].values()))
        self.assertEqual(self.cleanup.auth, {"fixture-neighbor"})
        self.assertNotIn(key, self.store.jobs)
        self.assertIn(key, self.store.receipts)
        self.assertEqual(self.begin(), key)
        self.assertNotIn(key, self.store.jobs)

    def test_missing_fence_and_residual_data_never_remove_auth(self):
        key = self.begin()
        self.cleanup.fence_allowed = False
        self.assertEqual(self.drive(key), "blocked")
        self.assertEqual(self.store.jobs[key][1].failures, MAX_FAILURES)
        self.assertEqual(set(self.cleanup.events), {Phase.FENCE})
        self.assertIn("fixture-owner", self.cleanup.auth)

        self.setUp()
        key = self.begin()
        self.cleanup.verify_dirty = True
        self.assertEqual(self.drive(key), "blocked")
        self.assertNotIn(Phase.AUTH, self.cleanup.events)
        self.assertIn("fixture-owner", self.cleanup.auth)

    def test_repeated_checkpoint_cursor_stops_instead_of_completing(self):
        key = self.begin()
        self.cleanup.stale_cursor = True
        self.assertEqual(self.drive(key), "blocked")
        self.assertNotIn(Phase.AUTH, self.cleanup.events)
        self.assertEqual(self.store.jobs[key][1].phase, Phase.PROFILE_HANDLES)


if __name__ == "__main__":
    unittest.main()
