"""Fixture-seeded terminal status: no test invokes or simulates successful Auth removal."""
from dataclasses import replace
import unittest

from account_erasure import LEASE_SECONDS, Phase, Rejected
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT, _JOB, _paths
from firestore_server import Firestore
from joined_terminal_lineage_demo import (
    _paths_for,capture_known_scope_manifest,observe_terminal_absence,retire_after_terminal,
)
from test_joined_known_scope_erasure_emulator import KnownScopeFixture


class TerminalFixture(unittest.TestCase):
    def setUp(self):
        fixture=KnownScopeFixture("test_actual_coordinator_restores_after_interrupted_mailbox_and_stops_auth")
        fixture.setUp()
        fixture.store.start_verified(fixture.identity,confirm=True)
        worker=fixture.worker()
        fixture.step_to(worker,Phase.VERIFY)
        lease=fixture.store.claim(fixture.key,fixture.now,LEASE_SECONDS)
        self.manifest=capture_known_scope_manifest(worker,lease)
        self.t=fixture
        self.paths=_paths_for(fixture.key)
        self.original=fixture.get(*self.paths)
        self.absent=lambda uid,generation:(uid,generation)==(fixture.uid,fixture.gen)

    def seed_terminal_component_state(self):
        # Deliberate state fixture for the terminal component. The prior worker
        # was never advanced into Auth and no real or fake delete was called.
        until=self.t.now+7200
        self.t.put((_JOB,self.t.key),{"state":"complete","expiresAt":until})
        for path in _paths(self.t.uid):
            self.t.put(path,{"state":"erasing","operation":self.t.key,"expiresAt":until})

    def test_unresolved_verify_does_not_allow_retirement_even_with_injected_absence(self):
        with self.assertRaises(Rejected):
            retire_after_terminal(self.t.store,self.t.uid,self.manifest,absent_synthetic=self.absent)
        self.assertEqual(self.t.get(*self.paths),self.original)
        self.assertIn(self.t.uid,self.t.auth)
        self.assertEqual(self.t.get((_JOB,self.t.key))[0].fields["phase"],Phase.VERIFY.value)

    def test_terminal_cas_retires_exact_six_and_preserves_short_lived_fences(self):
        self.seed_terminal_component_state()
        remaining=((_JOB,self.t.key),*_paths(self.t.uid),self.t.other_backup,self.t.other_profile)
        kept=self.t.get(*remaining)
        self.assertFalse(observe_terminal_absence(self.t.store,self.t.uid,self.manifest,absent_synthetic=self.absent))
        self.assertEqual(retire_after_terminal(self.t.store,self.t.uid,self.manifest,absent_synthetic=self.absent),
                         "lineage_retired")
        restart = FirestoreErasureStore(Firestore(_DEMO_PROJECT,emulator=True),demo=True,clock=lambda:self.t.now)
        self.assertTrue(observe_terminal_absence(restart,self.t.uid,self.manifest,absent_synthetic=self.absent))
        self.assertEqual(self.t.get(*remaining),kept)
        self.assertEqual(retire_after_terminal(self.t.store,self.t.uid,self.manifest,absent_synthetic=self.absent),
                         "lineage_already_absent")

    def test_terminal_orphan_descendant_and_unavailable_absence_proof_refuse_cleanup(self):
        self.seed_terminal_component_state()
        with self.assertRaises(Rejected):
            retire_after_terminal(self.t.store,self.t.uid,self.manifest,absent_synthetic=lambda *_:False)
        orphan=(*self.paths[0],"legacy","independent")
        self.t.put(orphan,{"shouldRemain":True})
        with self.assertRaises(Rejected):
            retire_after_terminal(self.t.store,self.t.uid,self.manifest,absent_synthetic=self.absent)
        self.assertEqual(self.t.get(*self.paths),self.original)
        self.assertIsNotNone(self.t.get(orphan)[0])

    def test_terminal_changed_generation_or_exact_version_does_not_retire(self):
        self.seed_terminal_component_state()
        # Even if a synthetic verifier asserts the altered principal's absence,
        # the same trusted generation must occur across all six original rows.
        with self.assertRaises(Rejected):
            retire_after_terminal(self.t.store,self.t.uid,replace(self.manifest,generation=self.t.gen+1),
                                  absent_synthetic=lambda *_:True)
        self.t.put(self.paths[0],self.original[0].fields | {"temporary_fixture_field": True})
        self.t.put(self.paths[0],self.original[0].fields)  # original content at a changed version
        self.assertNotEqual(self.t.get(self.paths[0])[0].version,self.original[0].version)
        before=self.t.get(*self.paths)
        with self.assertRaises(Rejected):
            retire_after_terminal(self.t.store,self.t.uid,self.manifest,absent_synthetic=self.absent)
        self.assertEqual(self.t.get(*self.paths),before)


if __name__=="__main__":
    result=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(TerminalFixture))
    if result.testsRun!=4 or result.skipped or not result.wasSuccessful():
        raise SystemExit(1)
