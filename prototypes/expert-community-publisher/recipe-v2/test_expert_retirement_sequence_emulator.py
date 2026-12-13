"""Only exact closed, generated single-Expert-publication demo fixtures."""
from hashlib import sha256
import os
import unittest
from urllib.request import Request, urlopen
from uuid import uuid4

from account_erasure import LEASE_SECONDS, PHASES, PREVIEW, Phase, Progress, Rejected, VerifiedIdentity
from erasure_identity import VerifiedErasureAuthentication
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT, _JOB
from expert_retirement_receipt import COLLECTION
from expert_retirement_seal_demo import SEAL_COLLECTION
from expert_retirement_sequence_demo import ExpertSequenceDemo, _ELIGIBLE
from firestore_server import Firestore
import test_legacy_expert_attribution_emulator as fixture


@unittest.skipUnless(os.getenv("FIRESTORE_EMULATOR_HOST"), "disposable loopback only")
class SequenceTests(unittest.TestCase):
    put = fixture.AttributionEmulatorTest.put
    seed = fixture.AttributionEmulatorTest.seed

    def setUp(self):
        host = os.environ["FIRESTORE_EMULATOR_HOST"]
        assert host.startswith("127.0.0.1:")
        self.db = Firestore(_DEMO_PROJECT, emulator=True)
        with urlopen(Request(f"http://{host}/emulator/v1/projects/{_DEMO_PROJECT}/databases/(default)/documents",
                             method="DELETE"), timeout=5):
            pass
        self.now = 1_799_999_999
        self.uid = "fixture_" + uuid4().hex
        self.gen = (self.now - 600) * 1000
        self.fake_auth = {self.uid: self.gen}
        self.store = FirestoreErasureStore(self.db, demo=True, clock=lambda: self.now)
        identity = VerifiedIdentity(self.uid, PREVIEW, True, self.now - 5)
        self.key = self.store.start_verified(VerifiedErasureAuthentication(identity, self.gen), confirm=True)
        for phase in PHASES[1:PHASES.index(Phase.EXPERT_PENDING) + 1]:
            self.assertTrue(self.store.save(self.claim(), Progress(phase=phase)))
        self.pub, self.owner, ident = self.seed(
            self.uid, public_overrides={"ownerKey": sha256(self.uid.encode()).hexdigest()})
        self.job = ("expertV2TrustedJobs", ident)
        self.review = ("expertV2PrivateReviews", ident)
        self.media = ("expertV2PublicMedia", self.pub)
        self.put(("expertV2PublicationCounts", self.owner), {"active": 1})
        self.put(("expertV2PublicFeed", "recent"), {"ids": [self.pub]})
        self.exclusive = True

    def claim(self):
        return self.store.claim(self.key, self.now, LEASE_SECONDS)

    def get(self, *paths):
        return self.db.transact(lambda tx: (self.db.read(tx, *paths), []), read_only=True)

    def component(self, generation=None):
        return ExpertSequenceDemo(self.db, self.store, generation=generation or self.gen,
                                  fake_writer_exclusive=lambda _: self.exclusive)

    def public_lease(self, previous):
        self.assertTrue(self.store.save(previous, Progress(phase=Phase.EXPERT_PUBLIC)))
        return self.claim()

    def test_durable_public_and_private_milestones_survive_lease_reconstruction(self):
        pending = self.claim()
        before = self.get(self.job, self.review, self.media)
        self.assertEqual(self.component().preserve_pending(pending), "pending_attribution_checkpointed")
        self.now += LEASE_SECONDS
        pending = self.claim()
        self.assertEqual(self.component().preserve_pending(pending), "pending_checkpoint_exists")
        self.assertEqual(self.get(self.job, self.review, self.media), before)
        public = self.public_lease(pending)
        self.assertEqual(self.component().advance_public(public), "synthetic_retirement_committed")
        self.assertIsNone(self.get(self.media)[0])
        self.assertEqual(self.get(self.job, self.review), before[:2])
        self.assertIsNotNone(self.get((COLLECTION, self.key))[0])
        self.assertEqual(self.get((SEAL_COLLECTION, self.key), (_ELIGIBLE, self.key)), [None, None])
        self.now += LEASE_SECONDS
        public = self.claim()
        self.assertEqual(self.component().advance_public(public), "synthetic_retirement_sealed")
        self.now += LEASE_SECONDS
        public = self.claim()
        self.assertEqual(self.component().advance_public(public), "private_rehearsal_eligibility_recorded")
        final = self.get((_ELIGIBLE, self.key))[0]
        self.assertEqual(self.component().advance_public(public), "private_milestone_already_recorded")
        self.assertEqual(self.get((_ELIGIBLE, self.key))[0], final)
        self.assertEqual(self.get(self.job, self.review), before[:2])
        self.assertEqual(self.get((_JOB, self.key))[0].fields["phase"], "expert_public")
        self.assertEqual(self.fake_auth, {self.uid: self.gen})

    def test_changed_original_version_or_generation_never_retires_media(self):
        pending = self.claim()
        self.assertEqual(self.component().preserve_pending(pending), "pending_attribution_checkpointed")
        review = self.get(self.review)[0]
        self.put(self.review, review.fields | {"fixtureRevision": 1})
        self.assertNotEqual(self.get(self.review)[0].version, review.version)
        public = self.public_lease(pending)
        before = self.get(self.job, self.review, self.media)
        with self.assertRaises(Rejected):
            self.component(self.gen + 1).advance_public(public)
        self.assertEqual(self.component().advance_public(public), "pending_attribution_missing_or_changed")
        self.assertEqual(self.get(self.job, self.review, self.media), before)
        self.assertEqual(self.get((COLLECTION, self.key), (SEAL_COLLECTION, self.key)), [None, None])

    def test_mixed_known_lanes_and_unsupported_root_do_not_checkpoint(self):
        pending = self.claim()
        self.seed("unrelated_fixture", public=False)
        self.assertEqual(self.component().preserve_pending(pending), "unsupported_mixed_fixture_roots")
        self.put(("legacyExpertCatalog", "synthetic"), {"data": "unknown"})
        with self.assertRaises(Rejected):
            self.component().preserve_pending(pending)
        self.assertIsNotNone(self.get(self.media)[0])
        self.assertEqual(self.fake_auth, {self.uid: self.gen})
