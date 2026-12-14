"""Disposable synthetic Firestore proof: the attribution gate precedes receipt writes."""
from hashlib import sha256
import os
import unittest
from unittest.mock import patch

from account_visibility_transport import PROJECT as AUTH_PROJECT
from durable_visibility_proof_demo import COLLECTION, PROJECT
from firestore_server import Firestore, FirestoreError
from preview_native_visibility_function import PreviewNativeVisibilityFunction, _QUOTA
from vector_account_visibility import VisibilityUnavailable
from visibility_app_proof_demo import ISSUER, PACKAGE, VerifiedAppAttestation

FLAG = ("config", "expertRecipeQueue")
OWNER = "synthetic_mint_owner"
CERT = "a" * 64
NOW = 1_800_000_000
KEY = sha256(OWNER.encode("ascii")).hexdigest()
ARGS = {"bearer": "synthetic-owner-token", "action": "hide", "revision": "0"}


@unittest.skipUnless(os.environ.get("POINTIFY_DISPOSABLE_VISIBILITY_TEST") == "1",
                     "explicit disposable loopback emulator required")
class MintPolicyTest(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(PROJECT, emulator=True)
        self.attributed = True
        self.allow_drop = False
        self.checks = []
        self.service = PreviewNativeVisibilityFunction(
            self.db, enabled=True, demo=True, clock=lambda: NOW,
            verify_firebase_revoked_checked=lambda _bearer: dict(
                uid=OWNER, sub=OWNER, aud=AUTH_PROJECT, iss=ISSUER,
                email_verified=True, iat=NOW - 5, exp=NOW + 100),
            verify_registered_app=self.attestation, registered_cert_sha256=CERT,
            admit_proof=self.admit, prove_attribution=self.attribution,
            prove_receipt_storage_ready=lambda db: db is self.db)
        self.put(FLAG, enabled=True)
        self.put((_QUOTA, KEY), count=0)

    def attribution(self, db, transaction, uid):
        self.assertIs(db, self.db)
        self.assertEqual(uid, OWNER)
        self.checks.append(transaction)
        return self.attributed

    def attestation(self, _evidence, *, expected_nonce):
        if self.allow_drop:
            self.put(FLAG, enabled=True)
        return VerifiedAppAttestation(AUTH_PROJECT, PACKAGE, CERT, expected_nonce, NOW + 30)

    def admit(self, db, txn, _kind, key, _now):
        self.assertEqual(key, KEY)
        self.assertEqual(txn, self.checks[-1])
        path = (_QUOTA, key)
        row, = db.read(txn, path)
        return [db.write(path, {"count": row.fields["count"] + 1}, version=row.version)]

    def put(self, path, **fields):
        self.db.request("POST", ":commit", {"writes": [self.db.write(path, fields)]})

    def get(self, path):
        return self.db.transact(lambda txn: (self.db.read(txn, path)[0], []), read_only=True)

    def issue(self, nonce):
        return self.service.issue(**ARGS, challenge=nonce, evidence="synthetic-evidence")

    def test_missing_or_non_boolean_flag_mints_nothing_and_charges_nothing(self):
        for fields in ({"enabled": True}, {"requireAttributedPublicMedia": False},
                       {"requireAttributedPublicMedia": "true"}):
            self.put(FLAG, **fields)
            # The fence should fail before joining ownership and before writing.
            request = self.db.request
            def no_commit(method, suffix, body=None):
                self.assertNotEqual(suffix, ":commit")
                return request(method, suffix, body)
            with patch.object(self.db, "request", side_effect=no_commit):
                with self.assertRaises(VisibilityUnavailable):
                    self.service.challenge(**ARGS)
        self.assertEqual(self.checks, [])
        self.assertEqual(self.get((_QUOTA, KEY)).fields["count"], 0)

    def test_upstream_policy_denial_remains_a_distinct_error_and_does_not_write(self):
        self.put(FLAG, requireAttributedPublicMedia=True)
        request = self.db.request

        def denied(method, suffix, body=None):
            if suffix == ":batchGet":
                raise FirestoreError(403)
            self.assertNotEqual(suffix, ":commit")
            return request(method, suffix, body)

        with patch.object(self.db, "request", side_effect=denied):
            with self.assertRaises(FirestoreError) as error:
                self.service.challenge(**ARGS)
        self.assertEqual(error.exception.code, 403)
        self.assertEqual(self.checks, [])
        self.assertEqual(self.get((_QUOTA, KEY)).fields["count"], 0)

    def test_attribution_loss_preserves_challenge_until_it_is_proved_again(self):
        self.put(FLAG, requireAttributedPublicMedia=True)
        self.attributed = False
        with self.assertRaises(VisibilityUnavailable):
            self.service.challenge(**ARGS)
        self.assertEqual(self.get((_QUOTA, KEY)).fields["count"], 0)
        self.attributed = True
        nonce = self.service.challenge(**ARGS)
        receipt = (COLLECTION, sha256(("nonce:" + nonce).encode("ascii")).hexdigest())
        self.assertIsNotNone(self.get(receipt))
        self.attributed = False
        with self.assertRaises(VisibilityUnavailable):
            self.issue(nonce)
        self.assertIsNotNone(self.get(receipt))
        self.assertEqual(self.get((_QUOTA, KEY)).fields["count"], 1)
        self.attributed = True
        self.assertRegex(self.issue(nonce), r"^[A-Za-z0-9_-]{43}$")
        self.assertIsNone(self.get(receipt))
        self.assertEqual(self.get((_QUOTA, KEY)).fields["count"], 2)

    def test_fence_is_rechecked_after_attestation_and_ticket_is_not_minted(self):
        self.put(FLAG, requireAttributedPublicMedia=True)
        nonce = self.service.challenge(**ARGS)
        self.allow_drop = True
        with self.assertRaises(VisibilityUnavailable):
            self.issue(nonce)
        # One verified attempt consumed the nonce, but no ticket was issued or charged.
        receipt = (COLLECTION, sha256(("nonce:" + nonce).encode("ascii")).hexdigest())
        self.assertIsNone(self.get(receipt))
        self.assertEqual(self.get((_QUOTA, KEY)).fields["count"], 1)
