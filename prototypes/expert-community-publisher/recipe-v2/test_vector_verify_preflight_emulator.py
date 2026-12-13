"""Real loopback Firestore only; no reusable live verification/deletion path."""
import os
import unittest
from unittest.mock import patch
from urllib.request import Request, urlopen

from account_erasure import LEASE_SECONDS, PREVIEW, Phase, Progress, Rejected, VerifiedIdentity
from erasure_identity import VerifiedErasureAuthentication
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT
from firestore_server import Firestore, Timestamp
from vector_verify_preflight_demo import VectorVerifyPreflightDemo

A, B = "synthetic_subject", "synthetic_neighbor"
ROOT = ("designs", B + "_1")
AT = Timestamp("2026-12-13T00:00:00Z")


@unittest.skipUnless(os.environ.get("FIRESTORE_EMULATOR_HOST"), "requires disposable demo Firestore")
class VectorVerifyEmulatorTest(unittest.TestCase):
    def setUp(self):
        host = os.environ["FIRESTORE_EMULATOR_HOST"]
        self.db = Firestore(_DEMO_PROJECT, emulator=True)
        with urlopen(Request(f"http://{host}/emulator/v1/projects/{_DEMO_PROJECT}/databases/(default)/documents",
                             method="DELETE"), timeout=5):
            pass
        self.now, self.generation = 1_799_999_999, 1_799_999_000_000
        self.quiesced = True
        self.store = FirestoreErasureStore(self.db, demo=True, clock=lambda: self.now)
        identity = VerifiedIdentity(A, PREVIEW, True, self.now - 2)
        key = self.store.start_verified(VerifiedErasureAuthentication(identity, self.generation), confirm=True)
        for phase in list(Phase)[1:list(Phase).index(Phase.VERIFY) + 1]:
            previous = self.store.claim(key, self.now, LEASE_SECONDS)
            self.assertTrue(self.store.save(previous, Progress(phase=phase)))
        self.previous = previous
        self.lease = self.store.claim(key, self.now, LEASE_SECONDS)
        self.service = VectorVerifyPreflightDemo(
            self.store, lookup_generation=lambda uid: self.generation if uid == A else None,
            writes_quiesced=lambda lease: self.quiesced and lease.owner_uid == A,
        )
        self.put(ROOT, ownerUid=B, slot="1", status="published", rating=1)
        self.put((*ROOT, "stars", B), createdAt=AT)
        self.put((*ROOT, "reactions", B), emoji="💗", updatedAt=AT)

    def put(self, path, **data):
        self.db.request("POST", ":commit", {"writes": [self.db.write(path, data)]})

    def observe(self):
        request = self.db.request

        def read_only(method, suffix, body=None):
            self.assertNotEqual(suffix, ":commit")
            if suffix == ":batchGet":
                self.assertNotIn(self.db.path((*ROOT, "stars", B)), body["documents"])
                self.assertNotIn(self.db.path((*ROOT, "reactions", B)), body["documents"])
            return request(method, suffix, body)

        with patch.object(self.db, "request", side_effect=read_only):
            return self.service.observe(self.lease)

    def test_empty_known_scope_preserves_neighbor_and_never_writes(self):
        result = self.observe()
        self.assertTrue(result.complete_for_scope)
        self.assertEqual(result.findings, ())

    def test_reports_authored_stars_reactions_and_profile_as_remaining(self):
        self.put((*ROOT, "stars", A), createdAt=AT)
        self.put((*ROOT, "reactions", A), emoji="💗", updatedAt=AT)
        self.put(("profiles", A), handle="lunar_fox_1234", displayName="lunar_fox_1234")
        self.put(("handles", "lunar_fox_1234"), uid=A)
        result = self.observe()
        self.assertFalse(result.complete_for_scope)
        self.assertEqual(set(result.findings),
                         {"authored_stars_present", "authored_reactions_present", "handle_present", "profile_present"})

    def test_ghost_on_missing_star_and_missing_own_vector_blocks(self):
        self.put((*ROOT, "stars", A, "unexpected", "metadata"), sample=True)
        self.put(("designs", A + "_1", "legacy", "document"), sample=True)
        result = self.observe()
        self.assertFalse(result.complete_for_scope)
        self.assertTrue({"missing_vector_parent", "orphan_under_missing_star",
                         "owned_vector_verification_incomplete"}.issubset(result.findings))

    def test_hidden_descendants_under_missing_reaction_and_profile_block(self):
        self.put((*ROOT, "reactions", A, "legacy", "reaction"), sample=True)
        self.put(("profiles", A, "legacy", "profile"), sample=True)
        result = self.observe()
        self.assertFalse(result.complete_for_scope)
        self.assertEqual(set(result.findings), {"descendants_under_reaction_path", "profile_descendants"})

    def test_pagination_exhaustion_is_not_absence(self):
        for slot in range(2, 10):
            self.put(("designs", B + "_" + str(slot)), ownerUid=B, slot=str(slot), status="published")
        with patch("vector_verify_preflight_demo.MAX_PAGES", 1):
            result = self.observe()
        self.assertFalse(result.complete_for_scope)
        self.assertIn("orphan_coverage_incomplete", result.findings)
        self.assertTrue(self.observe().complete_for_scope)

    def test_wrong_phase_wrong_generation_or_lost_fence_reject(self):
        with self.assertRaises(Rejected):
            self.service.observe(self.previous)
        self.generation += 1
        with self.assertRaises(Rejected):
            self.observe()
        self.generation -= 1
        self.quiesced = False
        with self.assertRaises(Rejected):
            self.observe()

    def test_lease_expiring_inside_census_rejects_clean_observation(self):
        from vector_verify_preflight_demo import census_page

        def advance(*args, **kwargs):
            self.now += LEASE_SECONDS
            return census_page(*args, **kwargs)

        with patch("vector_verify_preflight_demo.census_page", side_effect=advance):
            with self.assertRaises(Rejected):
                self.observe()
