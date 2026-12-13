"""Real synthetic begin/lease store; the Auth adapter is not called live."""
import os
import unittest
from uuid import uuid4

from account_erasure import PREVIEW, Rejected, VerifiedIdentity
from delete_account_function import Readiness, Reply, _handler, preview_delete_account_function
from erasure_identity import VerifiedErasureAuthentication
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT, _JOB, _job_key, _paths
from firestore_server import Firestore

BODY = b'{"action":"delete_pointify_account","confirm":true}'
TOKEN = "Bearer fixture.valid.token"


@unittest.skipUnless(os.getenv("FIRESTORE_EMULATOR_HOST"), "requires disposable loopback emulator")
class DeleteAccountFunctionTests(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(_DEMO_PROJECT, emulator=True)
        self.now = 1_799_999_999
        self.uid = "fixture_" + uuid4().hex
        self.neighbor = "neighbor_" + uuid4().hex
        self.generation = (self.now - 600) * 1000
        self.verified = VerifiedErasureAuthentication(
            VerifiedIdentity(self.uid, PREVIEW, True, self.now - 2), self.generation)
        self.operations = FirestoreErasureStore(self.db, demo=True, clock=lambda: self.now)
        self.ready = Readiness(True, True, True, True)
        self.seen = []
        def verify(token):
            self.seen.append(token)
            if token != "fixture.valid.token":
                raise Rejected("synthetic denied")
            return self.verified
        self.function = _handler(verify, self.operations, lambda _: self.ready)

    def call(self, *, raw=BODY, method="POST", authorization=TOKEN):
        return self.function(method=method, authorization=authorization, body=raw)

    def read(self, *paths):
        return self.db.transact(lambda tx: (self.db.read(tx, *paths), []), read_only=True)

    def test_default_off_no_sdk_or_database_use(self):
        f = preview_delete_account_function(None, None)
        self.assertEqual(f(method="POST", authorization=TOKEN, body=BODY),
                         Reply(503, "account_deletion_unavailable"))

    def test_pending_one_owner_transaction_and_replay_never_says_complete(self):
        subject = ("designs", self.uid + "_1")
        neighbor = ("designs", self.neighbor + "_1")
        self.db.request("POST", ":commit", {"writes": [
            self.db.write(subject, {"ownerUid": self.uid, "slot": "1", "status": "published"}),
            self.db.write(neighbor, {"ownerUid": self.neighbor, "slot": "1", "status": "published"}),
        ]})
        old_neighbor, = self.read(neighbor)
        expected = Reply(202, "deletion_pending")
        self.assertEqual(self.call(), expected)
        key = _job_key(self.uid)
        paths = ((_JOB, key), *_paths(self.uid), subject, neighbor)
        before = self.read(*paths)
        self.assertEqual(before[0].fields["createdAtMs"], self.generation)
        self.assertEqual(before[0].fields["phase"], "fence")
        self.assertEqual(before[3].fields["status"], "hidden")
        self.assertEqual(before[4], old_neighbor)
        self.assertEqual(self.call(), expected)
        self.assertEqual(self.read(*paths), before)
        self.assertEqual(self.read((_JOB, _job_key(self.neighbor)), *_paths(self.neighbor)), [None] * 3)

    def test_invalid_consent_auth_or_readiness_never_write(self):
        for raw in (b'{"action":"hide_account","confirm":true}',
                    b'{"action":"delete_pointify_account","confirm":true,"uid":"other"}',
                    b'{"action":"delete_pointify_account","confirm":true,"confirm":true}',
                    b'{"action":"delete_pointify_account","confirm":1}'):
            self.assertEqual(self.call(raw=raw).status, 400)
        self.assertEqual(self.call(method="GET").status, 405)
        self.assertEqual(self.seen, [])
        self.assertEqual(self.call(authorization="Bearer fixture.bad.token").status, 403)
        self.ready = Readiness(True, True, False, True)
        self.assertEqual(self.call().status, 503)
        self.assertEqual(self.read((_JOB, _job_key(self.uid)), *_paths(self.uid)), [None] * 3)

    def test_wrong_generation_on_valid_replay_cannot_replace_intent(self):
        self.assertEqual(self.call().status, 202)
        paths = ((_JOB, _job_key(self.uid)), *_paths(self.uid))
        record = self.read(*paths)
        self.verified = VerifiedErasureAuthentication(self.verified.identity, self.generation + 1)
        self.assertEqual(self.call().status, 503)
        self.assertEqual(self.read(*paths), record)
