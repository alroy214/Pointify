"""Real Firestore replay; terminal status is an explicit fixture, never Auth deletion."""
import unittest

from account_erasure import LEASE_SECONDS, Phase, Rejected
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT, _JOB, _paths
from firestore_server import Firestore
from joined_durable_terminal_handoff_demo import _path, prepare_known_scope_handoff, resume_known_scope_terminal
from joined_terminal_lineage_demo import _paths_for
from test_joined_known_scope_erasure_emulator import KnownScopeFixture


class DurableHandoffFixture(unittest.TestCase):
    def setUp(self):
        self.t=KnownScopeFixture("test_actual_coordinator_restores_after_interrupted_mailbox_and_stops_auth")
        t=self.t
        t.setUp()
        t.store.start_verified(t.identity,confirm=True)
        self.worker=t.worker()
        t.step_to(self.worker,Phase.VERIFY)
        self.lease=t.store.claim(t.key,t.now,LEASE_SECONDS)
        self.lineage=_paths_for(t.key)
        self.checkpoint=_path(t.key)

    def seed_terminal(self):
        t=self.t
        until=t.now+7200
        t.put((_JOB,t.key),{"state":"complete","expiresAt":until})
        for path in _paths(t.uid):
            t.put(path,{"state":"erasing","operation":t.key,"expiresAt":until})

    def new_store(self):
        return FirestoreErasureStore(Firestore(_DEMO_PROJECT,emulator=True),demo=True,clock=lambda:self.t.now)

    def resume(self,generation=None,*,proof=True):
        t=self.t
        return resume_known_scope_terminal(self.new_store(),t.uid,expected_generation=t.gen if generation is None else generation,
            absent_synthetic=lambda uid,actual:proof is True and (uid,actual)==(t.uid,t.gen))

    def test_restarted_terminal_reads_persisted_handoff_retires_atomically_and_replays(self):
        self.assertEqual(prepare_known_scope_handoff(self.worker,self.lease),"handoff_prepared")
        self.assertEqual(prepare_known_scope_handoff(self.worker,self.lease),"handoff_already_prepared")
        t=self.t
        # Checkpoint contains no raw UID, media ID, or timestamps of individual lineage rows.
        self.assertEqual(set(t.get(self.checkpoint)[0].fields),{"schema","operation","generation","versionDigest","expiresAt"})
        self.assertEqual(t.get((_JOB,t.key))[0].fields["phase"],Phase.VERIFY.value)
        self.assertIn(t.uid,t.auth)
        with self.assertRaises(Rejected):
            self.resume()
        self.seed_terminal()
        untouched=((*_paths(t.uid),(_JOB,t.key),t.other_profile,t.other_backup))
        before=t.get(*untouched)
        self.assertEqual(self.resume(),"durable_terminal_lineage_retired")
        self.assertEqual(t.get(*self.lineage,self.checkpoint),[None]*7)
        self.assertEqual(self.resume(),"terminal_lineage_already_absent")
        self.assertEqual(t.get(*untouched),before)

    def test_missing_handoff_and_unverified_subject_cannot_remove_lineage(self):
        self.seed_terminal()
        before=self.t.get(*self.lineage)
        with self.assertRaises(Rejected):
            self.resume()
        self.assertEqual(self.t.get(*self.lineage),before)

    def test_changed_handoff_and_wrong_auth_generation_refuse_without_mutation(self):
        self.assertEqual(prepare_known_scope_handoff(self.worker,self.lease),"handoff_prepared")
        t=self.t
        row=t.get(self.checkpoint)[0]
        t.put(self.checkpoint,row.fields|{"versionDigest":"a"*64})
        self.seed_terminal()
        before=t.get(*self.lineage,self.checkpoint)
        for args in ((t.gen,False),(t.gen+1,True),(t.gen,True)):
            with self.assertRaises(Rejected):
                self.resume(args[0],proof=args[1])
        self.assertEqual(t.get(*self.lineage,self.checkpoint),before)

    def test_expired_handoff_is_not_renewed_after_terminal(self):
        self.assertEqual(prepare_known_scope_handoff(self.worker,self.lease),"handoff_prepared")
        self.t.now+=7201
        self.seed_terminal()
        before=self.t.get(*self.lineage,self.checkpoint)
        with self.assertRaises(Rejected):
            self.resume()
        self.assertEqual(self.t.get(*self.lineage,self.checkpoint),before)


if __name__=="__main__":
    result=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(DurableHandoffFixture))
    if result.testsRun!=4 or result.skipped or not result.wasSuccessful():
        raise SystemExit(1)
