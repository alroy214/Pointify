import unittest

from account_erasure import LEASE_SECONDS, Phase, Progress, Rejected
from joined_erasure_verify_demo import observe_joined
from expert_private_removal_demo import CLEANUP, remove_sealed_private_pair
from expert_retirement_receipt import COLLECTION as PUBLIC_RECEIPTS
from expert_slot_cleanup_demo import (
    _state_path, observe_recipe_cleanup, retire_recipe_slots_and_private_receipt, stage_recipe_slots,
)
from test_expert_private_removal_emulator import PrivateRemovalTests
from test_legacy_expert_attribution_emulator import STAMP, RECIPE
from firestore_server import Timestamp


class Lifecycle(PrivateRemovalTests):
    def stage_and_retire_pair(self):
        pending = self.claim()
        self.assertEqual(self.component().preserve_pending(pending), "pending_attribution_checkpointed")
        self.assertEqual(stage_recipe_slots(self.component(), pending), "mailbox_preflight_recorded")
        public = self.public_lease(pending)
        for state in ("synthetic_retirement_committed", "synthetic_retirement_sealed",
                      "private_rehearsal_eligibility_recorded"):
            self.assertEqual(self.component().advance_public(public), state)
        self.assertEqual(remove_sealed_private_pair(self.component(), public), "synthetic_private_pair_retired")
        return public

    def test_atomic_owner_slot_and_receipt_retirement_replayed_and_independently_verified(self):
        lease = self.stage_and_retire_pair()
        owner_slot = ("expertRecipeRequests",self.uid,"slots","1")
        other_slot = ("expertRecipeRequests","fixture_neighbor","slots","1")
        self.put(other_slot, {"ownerUid":"fixture_neighbor","createdAt":Timestamp(STAMP),"recipe":RECIPE})
        receipt = (CLEANUP,self.key)
        immutable = ((PUBLIC_RECEIPTS,self.key),other_slot)
        old = self.get(*immutable)
        old_slot, old_receipt = self.get(owner_slot,receipt)
        public_cp = self.get(_state_path(lease))[0]
        self.assertNotIn(self.uid, str(public_cp.fields))
        saved_requests, handle = [], self.db.request

        def spy(method,suffix,body=None):
            if suffix == ":commit":
                saved_requests.append(body["writes"])
            return handle(method,suffix,body)
        self.db.request = spy
        try:
            self.assertEqual(retire_recipe_slots_and_private_receipt(self.component(), lease),
                             "mailbox_and_private_receipt_retired")
        finally:
            self.db.request=handle
        self.assertEqual(len(saved_requests),1)
        self.assertEqual(saved_requests[0][:2],[
            {"delete":self.db.path(path),"currentDocument":{"updateTime":row.version}}
            for path,row in ((owner_slot,old_slot),(receipt,old_receipt))])
        self.assertEqual(saved_requests[0][2]["currentDocument"],{"updateTime":public_cp.version})
        self.assertEqual(self.get(owner_slot,receipt,self.job,self.review),[None]*4)
        self.assertEqual(self.get(*immutable),old)
        self.now+=LEASE_SECONDS
        lease=self.claim()
        self.assertEqual(retire_recipe_slots_and_private_receipt(self.component(),lease),"mailbox_cleanup_replayed")
        preflight, _, _ = self.component()._status(lease)
        self.assertTrue(self.store.save(lease,Progress(phase=Phase.VERIFY)))
        verify = self.claim()
        self.assertTrue(observe_recipe_cleanup(self.component(),verify))
        joined = observe_joined(self.db,self.store,verify,original_generation=self.gen,preflight=preflight,
                                demo_quiesced=lambda _: self.exclusive)
        self.assertTrue(joined.known_public_vector_backup_clear, joined.findings)
        self.assertEqual(joined.findings, ("expert_retirement_receipt_retained_by_contract",))
        self.assertEqual(self.fake_auth,{self.uid:self.gen})

    def test_replaced_slot_or_unknown_descendant_keeps_data_and_receipt(self):
        lease=self.stage_and_retire_pair()
        slot=("expertRecipeRequests",self.uid,"slots","1")
        receipt=(CLEANUP,self.key)
        self.put((*slot,"unknown","fixture"),{"doNotDelete":True})
        preserved=self.get(slot,receipt)
        with self.assertRaises(Rejected):
            retire_recipe_slots_and_private_receipt(self.component(),lease)
        self.assertEqual(self.get(slot,receipt),preserved)
        self.db.request("POST",":commit",{"writes":[{"delete":self.db.path((*slot,"unknown","fixture"))}]})
        self.put(slot,preserved[0].fields | {"recipe": RECIPE | {"seed":2}})
        replaced=self.get(slot,receipt)
        with self.assertRaises(Rejected):
            retire_recipe_slots_and_private_receipt(self.component(),lease)
        self.assertEqual(self.get(slot,receipt),replaced)


if __name__ == "__main__":
    suite=unittest.TestSuite(Lifecycle(name) for name in (
        "test_atomic_owner_slot_and_receipt_retirement_replayed_and_independently_verified",
        "test_replaced_slot_or_unknown_descendant_keeps_data_and_receipt",
    ))
    result=unittest.TextTestRunner(verbosity=2).run(suite)
    if result.skipped or not result.wasSuccessful() or result.testsRun!=2:
        raise SystemExit(1)
