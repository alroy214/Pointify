import os
import unittest
from hashlib import sha256
from urllib.request import Request, urlopen
from uuid import uuid4

from account_erasure import Phase, PREVIEW, Rejected, VerifiedIdentity
from erasure_identity import VerifiedErasureAuthentication
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT, _JOB, _job_key
from expert_private_removal_demo import CLEANUP
from expert_retirement_receipt import COLLECTION as PUBLIC_RECEIPTS
from firestore_server import Firestore, Timestamp
from joined_known_scope_erasure_demo import JoinedKnownScopeErasureDemo
from test_legacy_expert_attribution_emulator import AttributionEmulatorTest

AT = Timestamp("2026-12-13T00:00:00Z")
PH = "lunar_fox_0413"
NH = "mint_otter_0321"


class KnownScopeFixture(unittest.TestCase):
    put = AttributionEmulatorTest.put
    seed = AttributionEmulatorTest.seed

    def setUp(self):
        host = os.environ["FIRESTORE_EMULATOR_HOST"]
        assert host.startswith("127.0.0.1:")
        self.db=Firestore(_DEMO_PROJECT,emulator=True)
        with urlopen(Request(f"http://{host}/emulator/v1/projects/{_DEMO_PROJECT}/databases/(default)/documents",
                             method="DELETE"), timeout=5):
            pass
        self.now=1_799_999_999
        self.uid="fixture_"+uuid4().hex
        self.neighbor="other_"+uuid4().hex
        self.gen=(self.now-600)*1000
        self.auth={self.uid:self.gen,self.neighbor:self.gen+1}
        self.store=FirestoreErasureStore(self.db,demo=True,clock=lambda:self.now)
        self.identity=VerifiedErasureAuthentication(
            VerifiedIdentity(self.uid,PREVIEW,True,self.now-5),self.gen)
        self.key=_job_key(self.uid)

        self.profile,self.handle=("profiles",self.uid),("handles",PH)
        self.other_profile,self.other_handle=("profiles",self.neighbor),("handles",NH)
        profile={"doodle":1,"updatedAt":AT,"avatarPointer":None}
        self.put(self.profile,profile|{"displayName":PH,"handle":PH})
        self.put(self.handle,{"uid":self.uid})
        self.put(self.other_profile,profile|{"displayName":NH,"handle":NH})
        self.put(self.other_handle,{"uid":self.neighbor})

        self.vector,self.other_vector=("designs",self.uid+"_1"),("designs",self.neighbor+"_1")
        self.star,self.other_star=(*self.other_vector,"stars",self.uid),(*self.other_vector,"stars",self.neighbor)
        vector=dict(slot="1",title="Pointer 1",description="",category="classic",version=1,
                    pointer=dict(shape="Arrow",fill=-1,outline=-16777216,size=32,stroke=1,opacity=1,x=.25,y=.25),
                    hasImage=False,status="published",createdAt=AT,updatedAt=AT)
        self.put(self.vector,vector|{"ownerUid":self.uid,"rating":0})
        self.put(self.other_vector,vector|{"ownerUid":self.neighbor,"rating":2})
        self.put(self.star,{"createdAt":AT})
        self.put(self.other_star,{"createdAt":AT})
        self.backup=("pointifyPrivateBackups",self.uid,"snapshots","current")
        self.other_backup=("pointifyPrivateBackups",self.neighbor,"snapshots","current")
        for path in (self.backup,self.other_backup):
            self.put(path,dict(schema=1,revision=1,updatedAt=AT,payload=b"synthetic"))
        pub, owner, job=self.seed(self.uid,public_overrides={"ownerKey":sha256(self.uid.encode()).hexdigest()})
        self.put(("expertV2PublicationCounts",owner),{"active":1})
        self.put(("expertV2PublicFeed","recent"),{"ids":[pub]})
        self.job,self.review,self.media=("expertV2TrustedJobs",job),("expertV2PrivateReviews",job),("expertV2PublicMedia",pub)
        self.slot=("expertRecipeRequests",self.uid,"slots","1")
        self.exclusive=True
        self.client_leaves = ((*self.profile,"blocks",self.neighbor), (*self.other_vector,"reports",self.uid),
                              (*self.other_vector,"reactions",self.uid))
        self.other_client_leaves = ((*self.other_vector,"reports",self.neighbor), (*self.other_vector,"reactions",self.neighbor))
        for path in (*self.client_leaves,*self.other_client_leaves):
            fields={"blocks":{"createdAt":AT},"reports":{"createdAt":AT,"reason":"other","details":"fixture"},
                    "reactions":{"updatedAt":AT,"emoji":"💗"}}[path[2]]
            self.put(path,fields)

    def get(self,*paths):
        return self.db.transact(lambda tx:(self.db.read(tx,*paths),[]),read_only=True)

    def worker(self,interrupt=None):
        return JoinedKnownScopeErasureDemo(self.db,self.store,uid=self.uid,generation=self.gen,expected_handle=PH,
                                            fixture_auth_generations=self.auth,
                                            fixture_writer_exclusive=lambda _:self.exclusive,before_mailbox=interrupt)

    def step_to(self,worker,phase):
        for _ in range(15):
            if self.get((_JOB,self.key))[0].fields["phase"]==phase.value:
                return
            self.assertEqual(worker.step(self.now),"advanced",self.get((_JOB,self.key))[0].fields["phase"])
        self.fail("durable phase did not advance")

    def stage_historical_v1(self):
        def records(uid):
            detail=("expertPublications",uid+"_2")
            child=(*detail,"media","current")
            index=("expertCatalog",uid+"_2")
            wire={"schema":1,"mime":"image/png","sha256":"f"*64,"payload":b"fixture"}
            self.put(detail,{"ownerUid":uid,"slot":"2","status":"published"})
            self.put(child,wire)
            self.put(index,{"ownerUid":uid,"status":"published","mime":"image/png"})
            return detail,child,index
        own=records(self.uid)
        other=records(self.neighbor)
        review=("expertStages","e"*64)
        lock=("expertStageLocks",self.uid)
        self.put(review,{"ownerUid":self.uid,"slot":3,"state":"pending","expiresAt":AT,"media":{"unchanged":True}})
        self.put(lock,{"state":"pending","ticket":"e"*64,"expiresAt":AT})
        return (*own,review,lock),other

    def test_historical_v1_both_public_and_private_rows_are_removed_without_affecting_neighbor(self):
        own,other=self.stage_historical_v1()
        before=self.get(*other)
        self.store.start_verified(self.identity,confirm=True)
        self.step_to(self.worker(),Phase.VERIFY)
        restart=self.worker()
        self.assertEqual(restart.step(self.now),"retry")
        self.assertTrue(restart.last_historical_clear)
        self.assertEqual(self.get(*own),[None]*5)
        self.assertEqual(self.get(*other),before)
        self.assertIn(self.uid,self.auth)

    def test_historical_v1_unknown_orphan_is_not_touched_and_prevents_progress(self):
        own,other=self.stage_historical_v1()
        orphan=("expertPublications",self.uid+"_4","media","unproven")
        self.put(orphan,{"legacy":True})
        self.store.start_verified(self.identity,confirm=True)
        w=self.worker()
        self.step_to(w,Phase.PROFILE_HANDLES)
        before=self.get(*own,*other,orphan)
        self.assertEqual(w.step(self.now),"retry")
        self.assertEqual(self.get(*own,*other,orphan),before)
        self.assertIn(self.uid,self.auth)

    def replace_public_with_legacy_shape(self):
        canonical, = self.get(self.media)
        self.put(self.media,{key:value for key,value in canonical.fields.items() if key != "ownerKey"})

    def test_legacy_media_removed_only_with_reconciled_trusted_ancestry(self):
        self.replace_public_with_legacy_shape()
        self.store.start_verified(self.identity,confirm=True)
        self.step_to(self.worker(),Phase.VERIFY)
        restart = self.worker()
        self.assertEqual(restart.step(self.now),"retry")
        self.assertTrue(restart.last_verified[2].known_public_vector_backup_clear)
        self.assertEqual(self.get(self.media,self.job,self.review,self.slot),[None]*4)
        self.assertEqual(self.get(("expertV2PublicFeed","recent"))[0].fields,{"ids":[]})
        self.assertIn(self.uid,self.auth)

    def test_legacy_media_without_canonical_recipe_proof_is_not_removed(self):
        self.replace_public_with_legacy_shape()
        self.db.transact(lambda _:(None,[{"delete":self.db.path(self.slot)}]))
        self.store.start_verified(self.identity,confirm=True)
        self.step_to(self.worker(),Phase.EXPERT_PENDING)
        original=self.get(self.media,self.job,self.review)
        self.assertEqual(self.worker().step(self.now),"retry")
        self.assertEqual(self.get(self.media,self.job,self.review),original)
        self.assertEqual(self.get((_JOB,self.key))[0].fields["phase"],Phase.EXPERT_PENDING.value)
        self.assertIn(self.uid,self.auth)

    def seed_quota(self):
        def account(day,uid):
            return ("expertV2QuotaAccount",day+"-"+sha256(uid.encode()).hexdigest())
        owned = tuple(account(day,self.uid) for day in ("2026-12-11","2026-12-13"))
        neighbor = account("2026-12-13",self.neighbor)
        community = ("expertV2QuotaCommunity","2026-12-13")
        for path in (*owned,neighbor):
            self.put(path,{"requests":0 if path == owned[0] else 3})
        self.put(community,{"primary":7,"renders":8})
        return owned,(neighbor,community)

    def test_quota_known_owner_rows_removed_without_touching_aggregate(self):
        owned,unaffected=self.seed_quota()
        curated,assets=self.seed_curated()
        self.store.start_verified(self.identity,confirm=True)
        before=self.get(*unaffected,*assets)
        self.step_to(self.worker(),Phase.VERIFY)
        restart=self.worker()
        self.assertEqual(restart.step(self.now),"retry")
        self.assertTrue(restart.last_quota_clear and restart.last_curated_clear)
        self.assertEqual(self.get(*owned,*curated),[None]*5)
        self.assertEqual(self.get(*unaffected,*assets),before)
        self.assertIn(self.uid,self.auth)

    def test_quota_unknown_layout_stops_and_no_owner_or_aggregate_writes(self):
        owned,unaffected=self.seed_quota()
        unknown=("expertV2QuotaAccount","2026-02-30-"+sha256(self.uid.encode()).hexdigest())
        self.put(unknown,{"requests":2})
        self.store.start_verified(self.identity,confirm=True)
        before=self.get(*owned,*unaffected,unknown)
        worker=self.worker()
        self.step_to(worker,Phase.PROFILE_HANDLES)
        self.assertEqual(worker.step(self.now),"retry")
        self.assertEqual(self.get(*owned,*unaffected,unknown),before)
        self.assertIn(self.uid,self.auth)

    def test_quota_refuses_mutation_when_writer_fence_drops(self):
        owned,unaffected=self.seed_quota()
        self.store.start_verified(self.identity,confirm=True)
        worker=self.worker()
        self.step_to(worker,Phase.PROFILE_HANDLES)
        self.exclusive=False
        before=self.get(*owned,*unaffected)
        self.assertEqual(worker.step(self.now),"retry")
        self.assertEqual(self.get(*owned,*unaffected),before)
        self.assertIn(self.uid,self.auth)

    def seed_curated(self):
        asset = "c" * 64
        board = ("expertPresetBoard", "b01")
        hidden = ("expertPresetBoard", "b03")
        ent = ("expertPresetEntitlements", self.uid)
        other = ("expertPresetBoard", "b02")
        other_ent = ("expertPresetEntitlements", self.neighbor)
        registry = ("expertPresetRegistry", asset)
        payload = (*registry, "payload", "current")
        for path, uid, status in ((board,self.uid,"published"),(other,self.neighbor,"published"),
                                  (hidden,self.uid,"hidden")):
            self.put(path, {"ownerUid":uid,"status":status,"assetId":asset,"updatedAt":AT})
        self.put(ent, {"enabled":True,"slot":"b01"})
        self.put(other_ent, {"enabled":True,"slot":"b02"})
        self.put(registry, {"approved":True,"modelSha256":"d"*64,"mime":"image/png","recipeVersion":2})
        self.put(payload, {"preserveFixturePayload":True})
        return (board,hidden,ent),(other,other_ent,registry,payload)

    def test_curated_removes_all_exact_owned_slots_without_removing_shared_assets(self):
        own, unaffected = self.seed_curated()
        self.store.start_verified(self.identity,confirm=True)
        before = self.get(*unaffected)
        self.step_to(self.worker(),Phase.VERIFY)
        checked = self.worker()
        self.assertEqual(checked.step(self.now),"retry")
        self.assertTrue(checked.last_curated_clear)
        self.assertEqual(self.get(*own),[None]*3)
        self.assertEqual(self.get(*unaffected),before)
        self.assertIn(self.uid,self.auth)

    def test_curated_orphan_descendant_blocks_and_is_not_removed(self):
        own, unaffected = self.seed_curated()
        orphan = ("expertPresetBoard","b10","historical","row")
        self.put(orphan,{"preserveFixture":True})
        self.store.start_verified(self.identity,confirm=True)
        before = self.get(*own,*unaffected,orphan)
        worker = self.worker()
        self.step_to(worker,Phase.PROFILE_HANDLES)
        self.assertEqual(worker.step(self.now),"retry")
        self.assertEqual(self.get(*own,*unaffected,orphan),before)
        self.assertIn(self.uid,self.auth)

    def test_curated_unknown_slot_halts_before_any_mutation(self):
        own, unaffected = self.seed_curated()
        unknown = ("expertPresetBoard","legacy99")
        self.put(unknown,{"ownerUid":self.uid})
        self.store.start_verified(self.identity,confirm=True)
        before = self.get(*own,*unaffected,unknown)
        worker = self.worker()
        self.step_to(worker,Phase.PROFILE_HANDLES)
        self.assertEqual(worker.step(self.now),"retry")
        self.assertEqual(self.get(*own,*unaffected,unknown),before)
        self.assertEqual(self.get((_JOB,self.key))[0].fields["phase"],Phase.PROFILE_HANDLES.value)
        self.assertIn(self.uid,self.auth)

    def test_actual_coordinator_restores_after_interrupted_mailbox_and_stops_auth(self):
        self.assertEqual(self.store.start_verified(self.identity,confirm=True),self.key)
        def interruption():
            raise OSError("disposable interruption after #197 before #207")
        original=self.worker(interruption)
        unaffected=(self.other_profile,self.other_handle,self.other_star,self.other_backup,*self.other_client_leaves)
        old=self.get(*unaffected)
        self.step_to(original,Phase.EXPERT_PUBLIC)
        self.assertEqual(self.get(self.profile,self.handle,self.vector,self.star,self.backup,*self.client_leaves),[None]*8)
        self.assertEqual(original.step(self.now),"retry")
        self.assertEqual(self.get(self.job,self.review,self.media),[None]*3)
        self.assertTrue(all(row is not None for row in self.get(self.slot,(CLEANUP,self.key))))
        self.assertIn(self.uid,self.auth)

        self.now+=2
        resumed=self.worker()
        self.step_to(resumed,Phase.VERIFY)
        self.assertEqual(self.get(self.slot,(CLEANUP,self.key)),[None]*2)
        self.assertEqual(resumed.step(self.now),"retry")
        profile,mailbox,known=resumed.last_verified
        self.assertTrue(resumed.last_client_leaves_clear)
        self.assertTrue(profile and mailbox and known.known_public_vector_backup_clear,known.findings)
        self.assertEqual(known.findings,("expert_retirement_receipt_retained_by_contract",))
        self.assertIsNotNone(self.get((PUBLIC_RECEIPTS,self.key))[0])
        self.assertEqual(self.get(*unaffected),old)
        self.assertEqual(self.get(self.other_vector)[0].fields["rating"],1)
        self.assertEqual(self.auth,{self.uid:self.gen,self.neighbor:self.gen+1})
        self.assertEqual(self.get((_JOB,self.key))[0].fields["phase"],Phase.VERIFY.value)
        self.assertEqual(self.get((_JOB,self.key))[0].fields["state"],"active")

    def test_unknown_root_keeps_fence_and_original_data(self):
        self.store.start_verified(self.identity,confirm=True)
        self.put(("unknownFixtureScope","row"),{"mustRemain":True})
        first=self.get(self.profile,self.vector,self.backup,self.slot,self.media,
                       ("unknownFixtureScope","row"))
        self.assertEqual(self.worker().step(self.now),"retry")
        self.assertEqual(self.get((_JOB,self.key))[0].fields["phase"],Phase.FENCE.value)
        self.assertEqual(self.get(self.profile,self.vector,self.backup,self.slot,self.media,
                                  ("unknownFixtureScope","row")),first)
        self.assertIn(self.uid,self.auth)


if __name__=="__main__":
    suite=unittest.TestSuite(KnownScopeFixture(name) for name in (
        "test_actual_coordinator_restores_after_interrupted_mailbox_and_stops_auth",
        "test_unknown_root_keeps_fence_and_original_data",
        "test_curated_removes_all_exact_owned_slots_without_removing_shared_assets",
        "test_curated_unknown_slot_halts_before_any_mutation",
        "test_curated_orphan_descendant_blocks_and_is_not_removed",
        "test_quota_known_owner_rows_removed_without_touching_aggregate",
        "test_quota_unknown_layout_stops_and_no_owner_or_aggregate_writes",
        "test_quota_refuses_mutation_when_writer_fence_drops",
        "test_legacy_media_removed_only_with_reconciled_trusted_ancestry",
        "test_legacy_media_without_canonical_recipe_proof_is_not_removed",
        "test_historical_v1_both_public_and_private_rows_are_removed_without_affecting_neighbor",
        "test_historical_v1_unknown_orphan_is_not_touched_and_prevents_progress",
    ))
    result=unittest.TextTestRunner(verbosity=2).run(suite)
    if result.skipped or not result.wasSuccessful() or result.testsRun!=12:
        raise SystemExit(1)
