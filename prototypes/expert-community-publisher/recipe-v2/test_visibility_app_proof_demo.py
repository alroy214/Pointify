from concurrent.futures import ThreadPoolExecutor
from dataclasses import replace
import unittest

from visibility_app_proof_demo import (
    ISSUER, MAX_ENTRIES, PACKAGE, PROJECT, TTL, ProofUnavailable,
    VerifiedAppAttestation, VisibilityAppProofDemo,
)

CERT = "a" * 64
OWNER = "synthetic_owner"


class ScopedProofTest(unittest.TestCase):
    def setUp(self):
        self.now = 10_000
        self.exp = self.now + 300
        self.revoked = set()
        self.calls = []
        self.attestation_changes = {}
        self.service = VisibilityAppProofDemo(
            verify_firebase_revoked_checked=self.verify_auth,
            verify_registered_app=self.verify_app,
            registered_cert_sha256=CERT, clock=lambda: self.now,
        )
        self.args = dict(bearer="owner-session-1", action="hide", revision="0")

    def verify_auth(self, bearer):
        if bearer in self.revoked:
            raise PermissionError
        uid = {"owner-session-1": OWNER, "owner-session-2": OWNER,
               "other-session": "synthetic_other", "unverified": OWNER}[bearer]
        return dict(uid=uid, sub=uid, email_verified=bearer != "unverified",
                    aud=PROJECT, iss=ISSUER, iat=9000, exp=self.exp)

    def verify_app(self, attestation, *, expected_nonce):
        self.calls.append(expected_nonce)
        if attestation != "fixture-provider-attestation":
            raise PermissionError
        return replace(VerifiedAppAttestation(PROJECT, PACKAGE, CERT, expected_nonce, self.now + 100),
                       **self.attestation_changes)

    def issue(self, nonce=None):
        return self.service.issue(**self.args, nonce=nonce or self.service.challenge(**self.args),
                                  attestation="fixture-provider-attestation")

    def consume(self, ticket, **changes):
        return self.service.consume(ticket=ticket, **(self.args | changes))

    def test_one_use_both_steps(self):
        nonce = self.service.challenge(**self.args)
        ticket = self.issue(nonce)
        with self.assertRaises(ProofUnavailable):
            self.issue(nonce)
        self.assertEqual(self.consume(ticket), OWNER)
        with self.assertRaises(ProofUnavailable):
            self.consume(ticket)

    def test_session_account_action_and_exact_canonical_revision(self):
        ticket = self.issue()
        for args in (dict(bearer="owner-session-2"), dict(bearer="other-session"), dict(action="restore"),
                     dict(action="review", revision=None), dict(revision="01"), dict(revision="1")):
            with self.subTest(args=args), self.assertRaises(ProofUnavailable):
                self.consume(ticket, **args)
        self.assertEqual(self.consume(ticket), OWNER)

    def test_wrong_binding_at_mint_does_not_call_provider(self):
        nonce = self.service.challenge(**self.args)
        for changes in ({"bearer":"other-session"}, {"action":"restore"}, {"revision":"1"}):
            with self.assertRaises(ProofUnavailable):
                self.service.issue(nonce=nonce, attestation="fixture-provider-attestation", **(self.args | changes))
        self.assertEqual(self.calls, [])
        self.assertEqual(self.consume(self.issue(nonce)), OWNER)

    def test_registered_app_nonce_certificate_and_provider_expiry(self):
        for changes in ({"project":"wrong"}, {"package":"wrong"}, {"cert_sha256":"b" * 64},
                        {"nonce":"wrong"}, {"expires_at":self.now}):
            with self.subTest(changes=changes):
                nonce = self.service.challenge(**self.args)
                self.attestation_changes = changes
                with self.assertRaises(ProofUnavailable):
                    self.issue(nonce)
                self.attestation_changes = {}
                with self.assertRaises(ProofUnavailable):
                    self.issue(nonce)  # failed genuine verification burns only this bound challenge.

    def test_ticket_expires_with_challenge_session_provider_and_clock(self):
        nonce = self.service.challenge(**self.args)
        self.now += TTL - 1
        ticket = self.issue(nonce)
        self.now += 1
        with self.assertRaises(ProofUnavailable):
            self.consume(ticket)
        self.exp = self.now + 3
        ticket = self.issue()
        self.now += 3
        with self.assertRaises(ProofUnavailable):
            self.consume(ticket)
        self.exp += 300
        self.attestation_changes = {"expires_at":self.now + 2}
        ticket = self.issue()
        self.now += 2
        with self.assertRaises(ProofUnavailable):
            self.consume(ticket)

    def test_auth_is_revalidated_before_issue_and_consume(self):
        with self.assertRaises(ProofUnavailable):
            self.service.challenge(**(self.args | {"bearer":"unverified"}))
        ticket = self.issue()
        self.revoked.add(self.args["bearer"])
        with self.assertRaises(ProofUnavailable):
            self.consume(ticket)
        self.revoked.clear()
        def revoke(*args, **kwargs):
            self.revoked.add(self.args["bearer"])
            return self.verify_app(*args, **kwargs)
        self.service._app = revoke
        with self.assertRaises(ProofUnavailable):
            self.issue()

    def test_review_and_restore_use_independent_proof_scopes(self):
        for action, revision in (("review", None), ("restore", "9223372036854775807")):
            self.args.update(action=action, revision=revision)
            ticket = self.issue()
            self.assertEqual(self.consume(ticket), OWNER)
        self.args["revision"] = "9223372036854775808"
        with self.assertRaises(ProofUnavailable):
            self.issue()

    def test_no_provider_or_shared_ticket_acceptance(self):
        with self.assertRaises(ProofUnavailable):
            VisibilityAppProofDemo(verify_firebase_revoked_checked=self.verify_auth,
                                   verify_registered_app=None, registered_cert_sha256=CERT, clock=lambda:self.now)
        with self.assertRaises(ProofUnavailable):
            self.consume("fixture-provider-attestation")

    def test_atomic_single_consumer(self):
        ticket = self.issue()
        def run(_):
            try:
                return self.consume(ticket)
            except ProofUnavailable:
                return None
        with ThreadPoolExecutor(max_workers=12) as pool:
            self.assertEqual(list(pool.map(run, range(24))).count(OWNER), 1)

    def test_bounded_memory_expiry(self):
        for _ in range(MAX_ENTRIES):
            self.service.challenge(**self.args)
        with self.assertRaises(ProofUnavailable):
            self.service.challenge(**self.args)
        self.now += TTL
        self.assertTrue(self.service.challenge(**self.args))
        self.assertEqual(len(self.service._entries), 1)


if __name__ == "__main__":
    unittest.main()
