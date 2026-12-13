"""Exact synthetic pair removal, never live data."""
import os
import unittest

from account_erasure import LEASE_SECONDS
from delete_account_rehearsal_demo import DeleteAccountRehearsal
from erase_profile_handle_demo import erase_fixture_profile
from test_delete_account_rehearsal_emulator import TOKEN
import test_delete_account_rehearsal_emulator as fixture

PH = "lunar_fox_0413"
NH = "mint_otter_0321"


@unittest.skipUnless(os.getenv("FIRESTORE_EMULATOR_HOST"), "requires disposable emulator")
class ProfileHandleTests(unittest.TestCase):
    put = fixture.FullFixtureRehearsalTests.put
    get = fixture.FullFixtureRehearsalTests.get
    start = fixture.FullFixtureRehearsalTests.start
    step_to = fixture.FullFixtureRehearsalTests.step_to

    def setUp(self):
        fixture.FullFixtureRehearsalTests.setUp(self)
        self.profile, self.claim = ("profiles", self.uid), ("handles", PH)
        self.neighbor_profile, self.neighbor_handle = ("profiles", self.neighbor), ("handles", NH)
        self.subject = {"handle": PH, "displayName": PH, "doodle": 1, "updatedAt": fixture.AT,
                        "backgroundIndex": 5, "avatarPointer": dict(
                            shape="Arrow", fill=-1, outline=-16777216, size=32, stroke=1,
                            opacity=1, x=.25, y=.25)}
        self.put(self.profile, self.subject)
        self.put(self.claim, {"uid": self.uid})
        self.put(self.neighbor_profile, {"handle": NH, "displayName": NH, "doodle": 0,
                                         "updatedAt": fixture.AT, "avatarPointer": None})
        self.put(self.neighbor_handle, {"uid": self.neighbor})

    def pair_worker(self):
        return DeleteAccountRehearsal(self.db, self.store, self.verified, TOKEN, self.auth,
                                      expected_handle=PH)

    def test_actual_pair_transaction_restart_and_idempotent_replay(self):
        w = self.pair_worker()
        self.start(w)
        self.step_to(w, "profile_handles")
        source = [self.get(self.profile), self.get(self.claim)]
        neighbors = [self.get(self.neighbor_profile), self.get(self.neighbor_handle)]
        first = self.store.claim(w.key, self.now, LEASE_SECONDS)
        request = self.db.request
        writes = []
        def capture(method, suffix, body=None):
            if suffix == ":commit":
                writes.extend(body["writes"])
            return request(method, suffix, body)
        self.db.request = capture
        try:
            page = erase_fixture_profile(self.store, first, expected_handle=PH,
                                         lookup_generation=self.auth.get, fixture_fenced=w._fixture_fenced)
        finally:
            self.db.request = request
        self.assertEqual(page.examined, 2)
        self.assertEqual(writes, [
            {"delete": self.db.path(path), "currentDocument": {"updateTime": row.version}}
            for path, row in zip((self.profile, self.claim), source, strict=True)
        ])
        self.assertIsNone(self.get(self.profile))
        self.assertIsNone(self.get(self.claim))
        # No stage checkpoint was written; reconstruct after the lease expires.
        self.now += LEASE_SECONDS
        resumed = self.pair_worker()
        self.assertEqual(resumed.step(self.now), "advanced")
        self.assertEqual(self.get(self.op).fields["phase"], "own_vectors")
        self.assertEqual([self.get(self.neighbor_profile), self.get(self.neighbor_handle)], neighbors)
        self.step_to(resumed, "auth")
        self.assertIn(self.uid, self.auth)

    def test_unknown_alias_mixed_or_neighbor_reference_refuses_pair(self):
        for variant in ("alias", "mixed", "neighbor", "descendant", "malformed_profile"):
            with self.subTest(variant=variant):
                self.setUp()
                if variant == "alias":
                    self.put(("handles", "cosmic_owl_5555"), {"uid": self.uid})
                elif variant == "mixed":
                    self.put(self.claim, {"uid": self.uid, "unknownField": 5})
                elif variant == "neighbor":
                    self.put(self.neighbor_profile, {"handle": PH, "displayName": PH})
                elif variant == "descendant":
                    self.put((*self.claim, "legacy", "fixture"), {"state": 3})
                else:
                    self.put(self.profile, self.subject | {"backgroundIndex": False})
                w = self.pair_worker()
                self.start(w)
                self.step_to(w, "profile_handles")
                before = [self.get(path) for path in (self.profile, self.claim, self.neighbor_profile)]
                self.assertEqual(w.step(self.now), "retry")
                self.assertEqual(self.get(self.op).fields["phase"], "profile_handles")
                self.assertEqual([self.get(path) for path in (self.profile, self.claim, self.neighbor_profile)], before)
                self.assertIn(self.uid, self.auth)
