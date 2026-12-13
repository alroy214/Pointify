"""Actual historical privileged publisher, fenced by the real #159 demo admission."""
from hashlib import sha256
import unittest
from unittest.mock import patch

from account_erasure import PREVIEW, VerifiedIdentity
from erasure_identity import VerifiedErasureAuthentication
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT
from expert_media_ingest import Reject
from firestore_server import FirestoreError
from test_durable_publisher import PublisherTest, Renderer


class HistoricalPrivilegedFence(unittest.TestCase):
    def setUp(self):
        scope=PublisherTest()
        scope._testMethodName=self._testMethodName
        with patch("test_durable_publisher.PROJECT",_DEMO_PROJECT):
            scope.setUp()
        self.f=scope
        self.owner=scope.uid
        self.marker=("communityAccountVisibility",sha256(self.owner.encode()).hexdigest())

    def fence(self):
        f=self.f
        now=int(f.now.timestamp())
        auth=VerifiedErasureAuthentication(VerifiedIdentity(self.owner,PREVIEW,True,now-1),(now-100)*1000)
        return FirestoreErasureStore(f.db,demo=True,clock=lambda:now).start_verified(auth,confirm=True)

    def test_hold_blocks_legacy_admin_render_before_lock_and_neighbor_is_unchanged(self):
        f=self.f
        peer="neighbor_legacy_guard"
        neighbor=("designs",peer+"_1")
        f.seed(neighbor,f.draft|{"ownerUid":peer})
        before=f.read(neighbor)[0]
        self.fence()
        self.assertEqual(f.read(self.marker)[0].fields["state"],"erasing")
        with patch.object(f.service.renderer,"render",wraps=f.service.renderer.render) as render:
            with self.assertRaises(Reject):
                f.generate(gif=False)
            render.assert_not_called()
        self.assertEqual(f.read(("expertStageLocks",self.owner),neighbor),[None,before])

    def test_real_fence_mid_render_blocks_private_stage_and_leaves_owned_lock_for_coordinator(self):
        f=self.f
        lock=("expertStageLocks",self.owner)
        captured=[]
        def render(recipe,*,expected_model_sha256):
            captured.append(f.read(lock)[0])
            self.fence()
            return Renderer().render(recipe,expected_model_sha256=expected_model_sha256)
        with patch.object(f.service.renderer,"render",side_effect=render):
            with self.assertRaises(Reject):
                f.generate(gif=False)
        self.assertEqual(len(captured),1)
        still,=f.read(lock)
        self.assertEqual(still,captured[0])
        self.assertEqual(still.fields["state"],"rendering")
        self.assertEqual(f.read(("expertStages",still.fields["ticket"]),f.publication,f.child,f.catalog),[None]*4)

    def test_held_historical_review_cannot_publish_or_cancel(self):
        f=self.f
        review=f.generate(gif=False)  # explicit missing marker: normal private review
        self.fence()
        paths=(("expertStages",f.service.receipt_id(review.receipt)),("expertStageLocks",self.owner),
               f.publication,f.child,f.catalog)
        before=f.read(*paths)
        with self.assertRaises(Reject):
            f.publish(review)
        with self.assertRaises(Reject):
            f.service.cancel(f.actor,receipt=review.receipt)
        self.assertEqual(f.read(*paths),before)

    def test_held_historical_publication_cannot_mutate_and_other_marker_does_not_apply(self):
        f=self.f
        f.seed(("communityAccountVisibility","b"*64),{"state":"erasing","operation":"c"*64})
        f.seed(self.marker,{"state":"hidden","revision":2})
        f.seed(("communityVectorAccountVisibility",self.owner),{"state":"hidden","revision":2})
        self.assertEqual(f.publish(f.generate(gif=False)),f.design)
        self.fence()
        before=f.read(f.publication,f.child,f.catalog)
        self.assertTrue(all(before))
        with self.assertRaises(Reject):
            f.service.hide(f.actor,slot=1,confirmed=True)
        self.assertEqual(f.read(f.publication,f.child,f.catalog),before)

    def test_malformed_or_omitted_marker_does_not_mutate_privileged_paths(self):
        f=self.f
        f.seed(self.marker,{"state":"unsupported"})
        with self.assertRaises(Reject):
            f.generate(gif=False)
        original=f.db.request
        def omitted(method,suffix,body=None):
            if suffix==":batchGet" and body.get("mask")=={"fieldPaths":["state"]}:
                return []
            return original(method,suffix,body)
        with patch.object(f.db,"request",side_effect=omitted), self.assertRaises(FirestoreError):
            f.generate(gif=False)
        self.assertIsNone(f.read(("expertStageLocks",self.owner))[0])


if __name__=="__main__":
    result=unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromTestCase(HistoricalPrivilegedFence))
    if result.testsRun!=5 or result.skipped or not result.wasSuccessful():
        raise SystemExit(1)
