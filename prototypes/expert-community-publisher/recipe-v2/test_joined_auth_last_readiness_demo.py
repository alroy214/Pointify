"""Actual disposable Firestore scope and synthetic read-only Auth observations."""
import unittest

from account_erasure import Phase,LEASE_SECONDS,Rejected
from erasure_store import _JOB
from joined_auth_last_readiness_demo import (
    AuthStatus,ObservedAuthRecord,VerifiedLookupNotFound,review_auth_last_readiness,
)
from joined_terminal_lineage_demo import _paths_for
from test_joined_known_scope_erasure_emulator import KnownScopeFixture


class Readiness(unittest.TestCase):
    def setUp(self):
        f=KnownScopeFixture("test_actual_coordinator_restores_after_interrupted_mailbox_and_stops_auth")
        f.setUp()
        f.store.start_verified(f.identity,confirm=True)
        self.w=f.worker()
        f.step_to(self.w,Phase.VERIFY)
        self.lease=f.store.claim(f.key,f.now,LEASE_SECONDS)
        self.f=f
        self.paths=((_JOB,f.key),*_paths_for(f.key),f.other_profile,f.other_backup)

    def inspect(self,lookup):
        f=self.f
        original=f.get(*self.paths)
        result=review_auth_last_readiness(self.w,self.lease,lookup_demo_only=lookup)
        self.assertEqual(f.get(*self.paths),original)
        self.assertEqual(f.get((_JOB,f.key))[0].fields["phase"],Phase.VERIFY.value)
        self.assertIn(f.uid,f.auth)
        return result

    def test_exact_original_generation_reports_missing_uid_exclusivity_not_ready(self):
        self.assertIs(self.inspect(lambda uid:ObservedAuthRecord(uid,self.f.gen)),AuthStatus.UID_REUSE_NOT_EXCLUDED)

    def test_new_generation_wrong_principal_and_untyped_absence_fail_closed(self):
        self.assertIs(self.inspect(lambda uid:ObservedAuthRecord(uid,self.f.gen+1)),
                      AuthStatus.DIFFERENT_ACCOUNT_GENERATION)
        self.assertIs(self.inspect(lambda _:ObservedAuthRecord(self.f.neighbor,self.f.gen)),
                      AuthStatus.AUTH_VIEW_UNAVAILABLE)
        self.assertIs(self.inspect(lambda _:None),AuthStatus.AUTH_VIEW_UNAVAILABLE)

    def test_typed_not_found_never_equates_to_terminal_completion(self):
        def not_found(_):
            raise VerifiedLookupNotFound()
        def unavailable(_):
            raise OSError("disposable transport failure")
        self.assertIs(self.inspect(not_found),AuthStatus.ABSENCE_IS_NOT_COMPLETION)
        self.assertIs(self.inspect(unavailable),AuthStatus.AUTH_VIEW_UNAVAILABLE)

    def test_during_lookup_changed_lineage_is_rejected_without_advancing(self):
        f=self.f
        record=self.paths[1]
        def shifts(uid):
            before=f.get(record)[0]
            f.put(record,before.fields|{"synthetic_field_change":True})
            return ObservedAuthRecord(uid,f.gen)
        with self.assertRaises(Rejected):
            review_auth_last_readiness(self.w,self.lease,lookup_demo_only=shifts)
        self.assertEqual(f.get((_JOB,f.key))[0].fields["phase"],Phase.VERIFY.value)
        self.assertIn(f.uid,f.auth)


if __name__=="__main__":
    result=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(Readiness))
    if result.testsRun!=4 or result.skipped or not result.wasSuccessful():
        raise SystemExit(1)
