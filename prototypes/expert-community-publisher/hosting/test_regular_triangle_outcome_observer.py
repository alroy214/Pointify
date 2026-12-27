"""Synthetic exact Triangle verification; no live identity, DB, sender or network."""
from hashlib import sha256
from time import time
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import jwt
from cryptography.hazmat.primitives.asymmetric import rsa

import regular_downstream_outcome as outcome
import regular_triangle_outcome_observer as observer
import test_regular_gallery_delivery as fixture
from firestore_server import Document, gallery_read_deadline
from gallery_event_review_receiver import _claims, EVENT_WRITER_AUDIENCE
from regular_event_runtime import _typed_post_commit
from regular_gallery_github_read import ISSUER


class ExactTriangleReadTest(unittest.TestCase):
    def setUp(self):
        self.assertEqual(observer._TRIANGLE_SLOT, 3)
        self.assertEqual(observer._TRIANGLE_RETRY_RUN, "51938104350")
        self.db = fixture.SharedCreatorPublicationTest().new_fixture()
        sender, retirement = Mock(return_value=True), Mock(return_value=True)
        mounted = _typed_post_commit(self.db, sender, retirement)
        result = fixture.invoke(self.db, mounted, "finalize", creator_enrollment=True,
                                finalize_receipt=True, render=fixture.fixture_render)
        self.assertEqual(result[1]["delivery"], "accepted")
        sender.assert_called_once()
        retirement.assert_not_called()
        event = sender.call_args.args[0]
        raw = event.dispatch_inputs()["event"]
        self.key = outcome._key(raw)
        self.path = (outcome.COLLECTION, self.key)
        # Adapt only the exact public pins to the committed fixture's slot 1.
        for module, name, value in (
            (observer, "_TRIANGLE_SLOT", 1),
            (outcome, "TRIANGLE_ALIAS", event.metadata["creatorAlias"]),
            (outcome, "TRIANGLE_STEM", event.metadata["stem"]),
            (outcome, "TRIANGLE_PNG", sha256(event.png).hexdigest()),
            (outcome, "TRIANGLE_PROFILE", sha256(event.profile).hexdigest()),
        ):
            active = patch.object(module, name, value)
            active.start()
            self.addCleanup(active.stop)
        self.row = {"schema": 1, "wireHash": self.key,
                    "firstRunId": outcome.TRIANGLE_RUN_ID, "firstSource": outcome.TRIANGLE_SOURCE,
                    "runId": observer._TRIANGLE_RETRY_RUN, "source": outcome.TRIANGLE_SOURCE,
                    "attempt": 2, "phase": "begun", "triangleNextSource": outcome.TRIANGLE_SOURCE}
        self.db.rows[self.path] = Document(fixture.AT, self.row)

    def observe_without_write(self):
        before, commits = dict(self.db.rows), list(self.db.commits)
        original = self.db.transact

        def checked(callback, *, read_only=False):
            self.assertTrue(read_only)
            self.assertIsNotNone(gallery_read_deadline())
            return original(callback, read_only=read_only)

        with patch.object(self.db, "transact", side_effect=checked) as tx,              patch.object(self.db, "write", side_effect=AssertionError("unexpected write")) as writer:
            try:
                return observer._read_exact_triangle_outcome(self.db)
            finally:
                self.assertEqual(tx.call_count, 1)
                writer.assert_not_called()
                self.assertEqual(self.db.rows, before)
                self.assertEqual(self.db.commits, commits)

    def test_exact_closed_phases_and_no_writes(self):
        for phase in ("begun", "mutation_started", "failed_final"):
            with self.subTest(phase=phase):
                self.db.rows[self.path] = Document(fixture.AT, self.row | {"phase": phase})
                self.assertEqual(self.observe_without_write(), phase)

    def test_missing_mismatched_unknown_and_incomplete_outcomes(self):
        variants = (None, {"runId": "51938104351"}, {"source": "a" * 40},
                    {"firstRunId": "51894449066"}, {"firstSource": "a" * 40},
                    {"attempt": 1}, {"triangleNextSource": "a" * 40},
                    {"wireHash": "a" * 64}, {"phase": "redrive_claimed"},
                    {"phase": "unknown"}, {"extra": "unexpected"})
        for variant in variants:
            with self.subTest(variant=variant):
                if variant is None:
                    self.db.rows.pop(self.path, None)
                else:
                    self.db.rows[self.path] = Document(fixture.AT, self.row | variant)
                with self.assertRaises(ValueError):
                    self.observe_without_write()
        self.db.rows[self.path] = Document(fixture.AT, self.row)
        original = self.db.read

        def incomplete(tx, *paths, require_complete, **kwargs):
            self.assertTrue(require_complete)
            if self.path in paths:
                raise ValueError("synthetic incomplete attestation")
            return original(tx, *paths, require_complete=require_complete, **kwargs)

        with patch.object(self.db, "read", side_effect=incomplete):
            with self.assertRaises(ValueError):
                self.observe_without_write()

    def test_changed_receipt_and_wrong_artifact_rejected(self):
        with patch.object(outcome, "TRIANGLE_PNG", "0" * 64):
            with self.assertRaises(ValueError):
                self.observe_without_write()
        self.db.hide()
        with self.assertRaises(ValueError):
            self.observe_without_write()


class ExactTriangleObserverIdentityTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        cls.jwks = SimpleNamespace(get_signing_key=lambda _: SimpleNamespace(key=cls.key.public_key()))

    def token(self, run, **override):
        now = int(time())
        claims = _claims({"source": outcome.TRIANGLE_SOURCE, "runId": run}) | {
            "iss": ISSUER, "aud": EVENT_WRITER_AUDIENCE, "iat": now - 1,
            "nbf": now - 1, "exp": now + 300,
        } | override
        return "Bearer " + jwt.encode(claims, self.key, algorithm="RS256", headers={"kid": "fixture"})

    def test_disabled_unpinned_or_terminal_observer_does_not_read(self):
        db = Mock(side_effect=AssertionError("unexpected DB read"))
        run = str(int(observer._TRIANGLE_RETRY_RUN) + 1)
        for enabled, approved in ((False, run), (True, None), (True, "bad"),
                                  (True, outcome.TRIANGLE_RUN_ID), (True, observer._TRIANGLE_RETRY_RUN)):
            self.assertIsNone(observer.make_triangle_outcome_observer(
                db, self.jwks, enabled=enabled, approved_observer_run=approved))
        db.assert_not_called()

    def test_existing_oidc_claims_exact_and_redacted_failure(self):
        run = str(int(observer._TRIANGLE_RETRY_RUN) + 1)
        db = Mock(return_value=object())
        observe = observer.make_triangle_outcome_observer(
            db, self.jwks, enabled=True, approved_observer_run=run)
        failure = {"status": "unavailable", "proof": False}
        cases = ({"run_id": str(int(run) + 1)}, {"run_attempt": "2"},
                 {"sha": "a" * 40}, {"workflow_sha": "a" * 40}, {"job_workflow_sha": "a" * 40},
                 {"actor_id": "1"}, {"environment": "other"}, {"repository_id": "1"},
                 {"workflow_ref": "other"}, {"ref": "refs/heads/other"}, {"aud": "other"},
                 {"exp": int(time()) - 120})
        with patch.object(observer, "_read_exact_triangle_outcome", return_value="begun") as read:
            for variant in cases:
                with self.subTest(variant=variant):
                    self.assertEqual(observe(self.token(run, **variant)), failure)
            self.assertEqual(observe(None), failure)
            db.assert_not_called()
            read.assert_not_called()
            self.assertEqual(observe(self.token(run)), {"status": "begun", "proof": True})
            db.assert_called_once()
            read.assert_called_once_with(db.return_value)
            read.side_effect = ValueError("synthetic sensitive details")
            self.assertEqual(observe(self.token(run)), failure)


if __name__ == "__main__":
    unittest.main()
