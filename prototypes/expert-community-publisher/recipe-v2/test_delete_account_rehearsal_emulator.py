"""Closed-world synthetic erase-only rehearsal, never a user account."""
import os
import unittest
from urllib.request import Request, urlopen
from uuid import uuid4

from account_erasure import PREVIEW, VerifiedIdentity
from delete_account_function import Reply
from delete_account_rehearsal_demo import DeleteAccountRehearsal
from erasure_identity import VerifiedErasureAuthentication
from erasure_store import FirestoreErasureStore, _DEMO_PROJECT, _JOB, _job_key
from firestore_server import Firestore, Timestamp

AT = Timestamp("2026-12-13T00:00:00Z")
BODY = b'{"action":"delete_pointify_account","confirm":true}'
TOKEN = "fake.owner.token"


@unittest.skipUnless(os.getenv("FIRESTORE_EMULATOR_HOST"), "requires disposable demo Firestore")
class FullFixtureRehearsalTests(unittest.TestCase):
    def setUp(self):
        self.db = Firestore(_DEMO_PROJECT, emulator=True)
        host = os.environ["FIRESTORE_EMULATOR_HOST"]
        assert host.startswith("127.0.0.1:")
        with urlopen(Request(f"http://{host}/emulator/v1/projects/{_DEMO_PROJECT}/databases/(default)/documents",
                             method="DELETE"), timeout=5):
            pass
        self.now = 1_799_999_999
        self.uid = "closed_erasure_" + uuid4().hex
        self.neighbor = "neighbor_" + uuid4().hex
        self.generation = (self.now - 600) * 1000
        self.verified = VerifiedErasureAuthentication(
            VerifiedIdentity(self.uid, PREVIEW, True, self.now - 5), self.generation)
        self.auth = {self.uid: self.generation, self.neighbor: self.generation + 1}
        self.store = FirestoreErasureStore(self.db, demo=True, clock=lambda: self.now)
        self.own = ("designs", self.uid + "_1")
        self.other = ("designs", self.neighbor + "_1")
        self.star = (*self.other, "stars", self.uid)
        self.other_star = (*self.other, "stars", self.neighbor)
        self.backup = ("pointifyPrivateBackups", self.uid, "snapshots", "current")
        self.other_backup = ("pointifyPrivateBackups", self.neighbor, "snapshots", "current")
        self.op = (_JOB, _job_key(self.uid))
        common = dict(slot="1", title="Pointer 1", description="", category="classic", version=1,
                      pointer=dict(shape="Arrow", fill=-1, outline=-16777216, size=32, stroke=1,
                                   opacity=1, x=.25, y=.25), hasImage=False, status="published",
                      createdAt=AT, updatedAt=AT)
        backup = dict(schema=1, revision=1, updatedAt=AT, payload=b"synthetic")
        for path, fields in ((self.own, common | dict(ownerUid=self.uid, rating=0)),
                             (self.other, common | dict(ownerUid=self.neighbor, rating=2)),
                             (self.star, dict(createdAt=AT)), (self.other_star, dict(createdAt=AT)),
                             (self.backup, backup), (self.other_backup, backup)):
            self.put(path, fields)

    def put(self, path, fields):
        self.db.request("POST", ":commit", {"writes": [self.db.write(path, fields)]})

    def get(self, path):
        return self.db.transact(lambda tx: (self.db.read(tx, path), []), read_only=True)[0]

    def worker(self, before_backup=lambda: None):
        return DeleteAccountRehearsal(self.db, self.store, self.verified, TOKEN, self.auth,
                                      before_backup=before_backup)

    def start(self, worker):
        self.assertEqual(worker.request(method="POST", authorization="Bearer " + TOKEN, body=BODY),
                         Reply(202, "deletion_pending"))

    def step_to(self, worker, phase):
        for _ in range(15):
            if self.get(self.op).fields["phase"] == phase:
                return
            self.assertEqual(worker.step(self.now), "advanced")
        self.fail("durable worker stuck")

    def test_partial_failure_restart_then_verify_and_fake_auth_last(self):
        def fail():
            raise OSError("disposable mid-backup interruption")
        first = self.worker(fail)
        self.start(first)
        other_star, other_backup = self.get(self.other_star), self.get(self.other_backup)
        neighbor = self.get(self.other).fields
        self.step_to(first, "private_backup")
        self.assertIsNone(self.get(self.own))
        self.assertIsNone(self.get(self.star))
        self.assertIsNotNone(self.get(self.backup))
        self.assertEqual(first.step(self.now), "retry")
        self.assertEqual(self.get(self.op).fields["phase"], "private_backup")
        self.assertEqual(self.get(self.op).fields["state"], "active")
        self.assertIn(self.uid, self.auth)
        self.now += 2
        resumed = self.worker()
        self.step_to(resumed, "auth")
        self.assertEqual(resumed.effects, ["independent_fixture_verify"])
        self.assertIn(self.uid, self.auth)
        self.assertIsNone(self.get(self.backup))
        # Reconstruct once more across the durable VERIFY -> AUTH checkpoint.
        final = self.worker()
        self.assertEqual(final.step(self.now), "complete")
        self.assertEqual(final.effects, ["fake_auth_removed"])
        self.assertEqual(self.get(self.op).fields["state"], "complete")
        self.assertNotIn("uid", self.get(self.op).fields)
        self.assertEqual(self.auth, {self.neighbor: self.generation + 1})
        self.assertEqual(self.get(self.other).fields, neighbor | {"rating": 1})
        self.assertEqual(self.get(self.other_star), other_star)
        self.assertEqual(self.get(self.other_backup), other_backup)

    def test_unsupported_expert_root_never_starts_cleanup_or_auth(self):
        self.put(("expertV2TrustedJobs", "unknown_fixture"), {"status": "unknown"})
        w = self.worker()
        self.start(w)
        for seconds in (0, 2, 4, 8, 16):
            self.now += seconds
            result = w.step(self.now)
        self.assertEqual(result, "blocked")
        self.assertEqual(self.get(self.op).fields["phase"], "fence")
        self.assertIsNotNone(self.get(self.own))
        self.assertIsNotNone(self.get(self.backup))
        self.assertTrue({self.uid, self.neighbor} <= self.auth.keys())
        self.assertEqual(w.effects, [])

    def test_residual_backup_at_independent_verify_keeps_fake_auth(self):
        w = self.worker()
        self.start(w)
        self.step_to(w, "verify")
        self.put(self.backup, {"schema": 1, "revision": 2, "updatedAt": AT,
                               "payload": b"independent residual probe"})
        self.assertEqual(w.step(self.now), "retry")
        self.assertEqual(self.get(self.op).fields["phase"], "verify")
        self.assertEqual(self.get(self.op).fields["state"], "active")
        self.assertIn(self.uid, self.auth)
        self.assertEqual(w.effects, ["independent_fixture_verify"])
