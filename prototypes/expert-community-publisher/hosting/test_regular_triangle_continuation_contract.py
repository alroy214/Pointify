"""Synthetic CAS contract only. No network, real credentials or live adapter."""
from dataclasses import replace
from hashlib import sha256
import unittest
from unittest.mock import Mock, patch

import regular_downstream_outcome as original
import regular_triangle_continuation_contract as contract
import test_regular_gallery_delivery as fixture
from firestore_server import Document
from regular_event_runtime import _typed_post_commit


class TriangleContinuationContractTest(unittest.TestCase):
    def setUp(self):
        self.db = fixture.SharedCreatorPublicationTest().new_fixture()
        exact, retirement = Mock(return_value=True), Mock(return_value=True)
        mounted = _typed_post_commit(self.db, exact, retirement)
        result = fixture.invoke(self.db, mounted, "finalize", creator_enrollment=True,
                                finalize_receipt=True, render=fixture.fixture_render)
        self.assertEqual(result[1]["delivery"], "accepted")
        exact.assert_called_once()
        retirement.assert_not_called()
        event = exact.call_args.args[0]
        self.raw = event.dispatch_inputs()["event"]
        self.key = original._key(self.raw)
        # Synthetic fixture only: adapt exact pins, never arbitrary production selectors.
        for module, name, value in (
            (contract, "WIRE_KEY", self.key),
            (original, "TRIANGLE_ALIAS", event.metadata["creatorAlias"]),
            (original, "TRIANGLE_STEM", event.metadata["stem"]),
            (original, "TRIANGLE_PNG", sha256(event.png).hexdigest()),
            (original, "TRIANGLE_PROFILE", sha256(event.profile).hexdigest()),
        ):
            active = patch.object(module, name, value)
            active.start()
            self.addCleanup(active.stop)
        self.db.downstream_continuation_key = self.key  # future fake adapter scope only
        self.old = (original.COLLECTION, self.key)
        self.companion = (contract.COLLECTION, self.key)
        self.old_doc = Document(fixture.AT, contract._old_fields())
        self.db.rows[self.old] = self.old_doc
        self.original_rows = dict(self.db.rows)
        self.admission = contract.AdmissionEvidence(self.key, contract.OLD_RUN,
                                                    contract.SOURCE, True, True, True)
        self.run = contract.RunIdentity(str(int(contract.OLD_RUN) + 1), contract.SOURCE,
                                        contract.ACTOR, contract.WORKFLOW, "1", self.key,
                                        contract._claim_id())
        self.binding = contract.DispatchEvidence(self.run, "a" * 64, True)

    def check_original(self):
        self.assertEqual({k: v for k, v in self.db.rows.items() if k != self.companion}, self.original_rows)

    def rejected(self, operation, *args, **kwargs):
        before, commits = dict(self.db.rows), list(self.db.commits)
        with self.assertRaises(ValueError):
            operation(self.db, self.raw, *args, **kwargs)
        self.assertEqual(self.db.rows, before)
        self.assertEqual(self.db.commits, commits)

    def claim(self):
        self.assertTrue(contract.claim(self.db, self.raw, self.admission, enabled=True))
        self.check_original()

    def bind(self):
        self.assertTrue(contract.bind(self.db, self.raw, self.binding, enabled=True))
        self.check_original()

    def phase(self, name):
        self.assertTrue(contract.record_phase(self.db, self.raw, self.run, name, enabled=True))
        self.check_original()

    def test_disabled_wrong_scope_and_evidence_denied(self):
        self.rejected(contract.claim, self.admission)
        for changed in (replace(self.admission, wire_hash="0" * 64),
                        replace(self.admission, terminal_run="1"),
                        replace(self.admission, source="0" * 40),
                        replace(self.admission, terminal_before_mutation=False),
                        replace(self.admission, complete_public_absence=False),
                        replace(self.admission, compatible_transport=False)):
            self.rejected(contract.claim, changed, enabled=True)
        self.db.downstream_continuation_key = None
        self.rejected(contract.claim, self.admission, enabled=True)
        self.db.downstream_continuation_key = self.key
        self.check_original()
        self.assertNotIn(self.companion, self.db.rows)

    def test_one_fresh_bound_run_and_grants_only_once(self):
        self.claim()
        self.rejected(contract.claim, self.admission, enabled=True)
        self.rejected(contract.record_phase, self.run, "begun", enabled=True)
        self.rejected(contract.bind, replace(self.binding, unique_binding=False), enabled=True)
        for identity in (replace(self.run, run_id=contract.OLD_RUN),
                         replace(self.run, actor="1"), replace(self.run, attempt="2"),
                         replace(self.run, source="0" * 40), replace(self.run, workflow="other"),
                         replace(self.run, wire_hash="0" * 64), replace(self.run, claim_id="0" * 64)):
            self.rejected(contract.bind, replace(self.binding, identity=identity), enabled=True)
        self.bind()
        self.rejected(contract.bind, self.binding, enabled=True)
        self.rejected(contract.record_phase, replace(self.run, run_id=str(int(self.run.run_id) + 1)),
                      "begun", enabled=True)
        self.phase("begun")
        self.rejected(contract.record_phase, self.run, "begun", enabled=True)
        self.phase("mutation_started")
        self.rejected(contract.record_phase, self.run, "mutation_started", enabled=True)
        self.rejected(contract.record_phase, self.run, "prewrite_failed", enabled=True)
        self.phase("review_claimed")
        self.rejected(contract.record_phase, self.run, "review_claimed", enabled=True)
        self.assertEqual(self.db.rows[self.companion].fields["phase"], "review_claimed")
        self.check_original()

    def test_uncertain_commit_and_dispatch_never_reclaim(self):
        original_tx = self.db.transact

        def lost_response(callback, **kwargs):
            original_tx(callback, **kwargs)
            raise RuntimeError("synthetic lost transaction response")

        with patch.object(self.db, "transact", side_effect=lost_response):
            with self.assertRaises(RuntimeError):
                contract.claim(self.db, self.raw, self.admission, enabled=True)
        self.assertEqual(self.db.rows[self.companion].fields["phase"], "claimed")
        self.rejected(contract.claim, self.admission, enabled=True)
        self.rejected(contract.record_phase, self.run, "begun", enabled=True)
        self.rejected(contract.bind, replace(self.binding, unique_binding=False), enabled=True)
        # Only a separately proven unique dispatch can consume the claimed epoch.
        self.bind()
        self.phase("begun")
        with patch.object(self.db, "transact", side_effect=lost_response):
            with self.assertRaises(RuntimeError):
                contract.record_phase(self.db, self.raw, self.run, "mutation_started", enabled=True)
        self.assertEqual(self.db.rows[self.companion].fields["phase"], "mutation_started")
        self.rejected(contract.record_phase, self.run, "mutation_started", enabled=True)
        self.rejected(contract.record_phase, self.run, "prewrite_failed", enabled=True)
        self.check_original()

    def test_failed_before_grant_and_missing_or_changed_old_row(self):
        for bad in (None, self.old_doc.fields | {"phase": "mutation_started"},
                    self.old_doc.fields | {"runId": "1"}):
            if bad is None:
                self.db.rows.pop(self.old, None)
            else:
                self.db.rows[self.old] = Document(fixture.AT, bad)
            self.rejected(contract.claim, self.admission, enabled=True)
        self.db.rows[self.old] = self.old_doc
        read = self.db.read

        def incomplete(tx, *paths, require_complete, **kwargs):
            self.assertTrue(require_complete)
            if self.old in paths:
                raise ValueError("synthetic incomplete read")
            return read(tx, *paths, require_complete=require_complete, **kwargs)

        with patch.object(self.db, "read", side_effect=incomplete):
            self.rejected(contract.claim, self.admission, enabled=True)
        with patch.object(original, "TRIANGLE_PNG", "0" * 64):
            self.rejected(contract.claim, self.admission, enabled=True)
        self.claim()
        self.bind()
        self.phase("begun")
        self.phase("prewrite_failed")
        self.rejected(contract.record_phase, self.run, "mutation_started", enabled=True)
        self.rejected(contract.claim, self.admission, enabled=True)
        self.check_original()

    def test_exact_recorded_reply_is_only_local_helper_contract(self):
        start = Mock()
        body = contract.synthetic_recorded_reply(start)
        self.assertEqual(body, [b'{"status":"recorded"}'])
        status, headers = start.call_args.args
        self.assertEqual(status, "200 OK")
        self.assertIn(("Content-Type", "application/json"), headers)
        self.assertEqual([v for k, v in headers if k.lower() == "content-length"], ["21"])
        self.assertFalse(any(k.lower() in ("content-encoding", "transfer-encoding") for k, _ in headers))


if __name__ == "__main__":
    unittest.main()
