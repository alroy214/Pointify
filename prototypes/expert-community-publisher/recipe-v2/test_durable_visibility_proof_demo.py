from concurrent.futures import ThreadPoolExecutor
import os
from threading import Barrier
import unittest
from urllib.request import Request, urlopen

from durable_visibility_proof_demo import COLLECTION, PROJECT, DurableVisibilityProofDemo
from firestore_server import Firestore, FirestoreError
from vector_account_visibility import VisibilityUnavailable, change_visibility
from visibility_app_proof_demo import (
    ISSUER, PACKAGE, PROJECT as AUTH_PROJECT, TTL, ProofUnavailable, VerifiedAppAttestation,
)

A, B = "synthetic_subject", "synthetic_neighbor"
DESIGN, NEIGHBOR = ("designs", A + "_1"), ("designs", B + "_1")
CERT = "a" * 64


@unittest.skipUnless(os.getenv("FIRESTORE_EMULATOR_HOST"), "disposable local emulator only")
class DurableVisibilityTest(unittest.TestCase):
    def setUp(self):
        host = os.environ["FIRESTORE_EMULATOR_HOST"]
        assert host.startswith("127.0.0.1:")
        with urlopen(Request(f"http://{host}/emulator/v1/projects/{PROJECT}/databases/(default)/documents",
                             method="DELETE"), timeout=5):
            pass
        self.now = 1_800_000_000
        self.ready = True
        self.revoked = False
        self.db = Firestore(PROJECT, emulator=True)
        self.second_db = Firestore(PROJECT, emulator=True)
        self.write(DESIGN, ownerUid=A, slot="1", status="published")
        self.write(NEIGHBOR, ownerUid=B, slot="1", status="published")
        self.fresh_workers()
        self.args = dict(bearer="subject-session", action="hide", revision="0")

    def fresh_workers(self):
        opts = dict(verify_firebase_revoked_checked=self.identity, verify_registered_app=self.verifier,
                    registered_cert_sha256=CERT, clock=lambda: self.now)
        self.first = DurableVisibilityProofDemo(self.db, **opts)
        self.second = DurableVisibilityProofDemo(self.second_db, **opts)

    def identity(self, bearer):
        if self.revoked:
            raise PermissionError
        uid = {"subject-session": A, "subject-refreshed": A, "neighbor-session": B}[bearer]
        return dict(sub=uid, uid=uid, aud=AUTH_PROJECT, iss=ISSUER, email_verified=True,
                    iat=1_799_999_900, exp=self.now + 300)

    def verifier(self, evidence, *, expected_nonce):
        if evidence != "synthetic-attested." + expected_nonce:
            raise PermissionError
        return VerifiedAppAttestation(AUTH_PROJECT, PACKAGE, CERT, expected_nonce, self.now + 300)

    def provenance(self, db, tx, uid):
        return self.ready and uid == A

    def write(self, path, **data):
        self.db.request("POST", ":commit", {"writes": [self.db.write(path, data)]})

    def read(self, *paths):
        return self.db.transact(lambda tx: (self.db.read(tx, *paths), []), read_only=True)

    def issue(self, **overrides):
        args = self.args | overrides
        nonce = self.first.challenge(**args)
        ticket = self.second.issue(**args, nonce=nonce, attestation="synthetic-attested." + nonce)
        return nonce, ticket

    def use(self, ticket, *, worker=None, hidden=True, revision="0", bearer="subject-session"):
        return (worker or self.first).consume_and_change(
            bearer=bearer, hidden=hidden, revision=revision, ticket=ticket, require_ready=self.provenance,
        )

    def test_restart_handoff_atomic_hide_then_restore(self):
        nonce, ticket = self.issue()
        with self.assertRaises(ProofUnavailable):
            self.first.issue(**self.args, nonce=nonce, attestation="synthetic-attested." + nonce)
        self.fresh_workers()
        request = self.db.request
        commits = []
        def observe(method, suffix, body=None):
            if suffix == ":commit":
                commits.append(body["writes"])
            return request(method, suffix, body)
        self.db.request = observe
        self.assertEqual(self.use(ticket), {"state":"hidden","revision":1})
        self.assertEqual(len(commits), 1)
        self.assertIn("/" + COLLECTION + "/", commits[0][0]["delete"])
        self.assertEqual(len(commits[0]), 4)  # receipt + vector row + paired visibility gates
        self.assertEqual([row.fields["status"] for row in self.read(DESIGN, NEIGHBOR)], ["hidden","published"])
        with self.assertRaises(ProofUnavailable):
            self.use(ticket, worker=self.second)
        _, restore = self.issue(action="restore", revision="1")
        self.assertEqual(self.use(restore, worker=self.second, hidden=False, revision="1"),
                         {"state":"visible","revision":2})

    def test_two_atomic_competitors_one_result_and_one_revision(self):
        _, ticket = self.issue()
        barrier = Barrier(2)
        def call(worker):
            barrier.wait()
            try:
                return self.use(ticket, worker=worker)["revision"]
            except ProofUnavailable:
                return None
        with ThreadPoolExecutor(max_workers=2) as pool:
            self.assertCountEqual(list(pool.map(call, (self.first, self.second))), [1, None])
        self.assertEqual(self.read(("communityVectorAccountVisibility", A))[0].fields["revision"], 1)

    def test_conflict_or_guard_failure_leaves_ticket_and_design_untouched(self):
        _, ticket = self.issue()
        self.ready = False
        with self.assertRaises(VisibilityUnavailable):
            self.use(ticket)
        self.assertEqual(self.read(DESIGN)[0].fields["status"], "published")
        self.ready = True
        change_visibility(self.db, verified_uid=A, email_verified=True, hidden=True, expected_revision=0,
                          require_ready=self.provenance)
        with self.assertRaises(VisibilityUnavailable):
            self.use(ticket)
        self.assertIsNotNone(self.read(self.second._path("ticket", ticket))[0])
        self.assertEqual(self.read(("communityVectorAccountVisibility", A))[0].fields["revision"], 1)

    def test_wrong_scope_and_expiry_do_not_touch_visibility(self):
        _, ticket = self.issue()
        for scope in (dict(hidden=False), dict(revision="1"), dict(bearer="neighbor-session"),
                      dict(bearer="subject-refreshed")):
            with self.subTest(scope=scope), self.assertRaises(ProofUnavailable):
                self.use(ticket, worker=self.second, **scope)
        self.revoked = True
        with self.assertRaises(ProofUnavailable):
            self.use(ticket)
        self.revoked = False
        self.now += TTL
        with self.assertRaises(ProofUnavailable):
            self.use(ticket)
        self.assertEqual(self.read(DESIGN)[0].fields["status"], "published")

    def test_review_is_shared_single_use_but_no_mutation_can_bypass_atomic_route(self):
        _, ticket = self.issue(action="review", revision=None)
        self.assertEqual(self.first.consume(bearer=self.args["bearer"], action="review", revision=None,
                                            ticket=ticket), A)
        with self.assertRaises(ProofUnavailable):
            self.second.consume(bearer=self.args["bearer"], action="review", revision=None, ticket=ticket)
        _, ticket = self.issue()
        with self.assertRaises(ProofUnavailable):
            self.first.consume(**self.args, ticket=ticket)
        self.assertEqual(self.read(DESIGN)[0].fields["status"], "published")

    def test_failed_commit_is_not_partial(self):
        _, ticket = self.issue()
        request = self.db.request
        def fail_commit(method, suffix, body=None):
            if suffix == ":commit":
                raise FirestoreError("INTERNAL")
            return request(method, suffix, body)
        self.db.request = fail_commit
        try:
            with self.assertRaises(FirestoreError):
                self.use(ticket)
        finally:
            self.db.request = request
        self.assertEqual(self.read(DESIGN)[0].fields["status"], "published")
        self.assertEqual(self.use(ticket, worker=self.second)["revision"], 1)
