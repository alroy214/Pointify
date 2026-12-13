"""Test expiry proof only in the same disposable Firestore lifecycle, no Auth deletion."""
import unittest

from account_erasure import Rejected
from erasure_store import _JOB,_paths
from joined_durable_terminal_handoff_demo import _path,prepare_known_scope_handoff
from joined_terminal_guard_expiry_demo import expiry_path,purge_expired_known_scope_guard
from test_joined_durable_terminal_handoff_demo import DurableHandoffFixture


class ExpiryFixture(unittest.TestCase):
    def setUp(self):
        self.scenario=DurableHandoffFixture(
            "test_restarted_terminal_reads_persisted_handoff_retires_atomically_and_replays")
        self.scenario.setUp()
        self.t=self.scenario.t
        self.meta=((_JOB,self.t.key),*_paths(self.t.uid),expiry_path(self.t.key))

    def finish_lineage(self):
        scenario=self.scenario
        self.assertEqual(prepare_known_scope_handoff(scenario.worker,scenario.lease),"handoff_prepared")
        scenario.seed_terminal()
        self.assertEqual(scenario.resume(),"durable_terminal_lineage_retired")

    def purge(self,generation=None,proof=True):
        t=self.t
        return purge_expired_known_scope_guard(self.scenario.new_store(),t.uid,
            expected_generation=t.gen if generation is None else generation,
            absent_synthetic=lambda *_:proof is True)

    def test_durable_expiry_preserves_guards_until_deadline_then_purges_and_replays(self):
        self.finish_lineage()
        t=self.t
        meta=self.t.get(*self.meta)
        self.assertEqual(set(meta[-1].fields),{"schema","binding","expiresAt"})
        keep=t.get(t.other_profile,t.other_backup)
        t.now+=7199
        with self.assertRaises(Rejected):
            self.purge()
        self.assertEqual(t.get(*self.meta),meta)
        t.now+=1
        self.assertEqual(self.purge(),"expired_terminal_guards_purged")
        self.assertEqual(t.get(*self.meta),[None]*4)
        self.assertEqual(self.purge(),"no_terminal_records")
        self.assertEqual(t.get(t.other_profile,t.other_backup),keep)
        self.assertIn(t.uid,t.auth)  # never invokes any (even fake) Auth deletion.

    def test_missing_terminal_authority_or_changed_generation_never_disarms_holds(self):
        self.finish_lineage()
        t=self.t
        t.now+=7200
        old=t.get(*self.meta)
        with self.assertRaises(Rejected):
            self.purge(proof=False)
        with self.assertRaises(Rejected):
            self.purge(generation=t.gen+1)
        self.assertEqual(t.get(*self.meta),old)
        t.put(self.meta[1],old[1].fields|{"expiresAt":t.now+1})
        changed=t.get(*self.meta)
        with self.assertRaises(Rejected):
            self.purge()
        self.assertEqual(t.get(*self.meta),changed)

    def test_expiry_cannot_skip_lineage_or_orphan_check(self):
        scenario=self.scenario
        self.assertEqual(prepare_known_scope_handoff(scenario.worker,scenario.lease),"handoff_prepared")
        scenario.seed_terminal()
        t=self.t
        t.now+=7200
        remain=(*scenario.lineage,_path(t.key),*self.meta)
        before=t.get(*remain)
        with self.assertRaises(Rejected):
            self.purge()
        self.assertEqual(t.get(*remain),before)

    def test_orphan_descendant_after_terminal_prevents_purge(self):
        self.finish_lineage()
        t=self.t
        t.now+=7200
        orphan=(*self.scenario.lineage[0],"legacy","unknown")
        t.put(orphan,{"keep":True})
        before=t.get(*self.meta,orphan)
        with self.assertRaises(Rejected):
            self.purge()
        self.assertEqual(t.get(*self.meta,orphan),before)


if __name__=="__main__":
    result=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(ExpiryFixture))
    if result.testsRun!=4 or result.skipped or not result.wasSuccessful():
        raise SystemExit(1)
