"""Synthetic-only proofs of the downstream one-redrive disposition contract."""
import unittest
from unittest.mock import patch
from types import SimpleNamespace

import regular_downstream_outcome as outcome

KEY = "a" * 64
SOURCE = "b" * 40
NEXT = "c" * 40
STABLE = "d" * 64


class DownstreamOutcomeTest(unittest.TestCase):
    def begin(self):
        return outcome.transition(None, KEY, SOURCE, "10", "begun")

    def failed(self):
        return outcome.transition(self.begin(), KEY, SOURCE, "10", "prewrite_failed")

    def test_single_explicit_prewrite_redrive(self):
        prior = self.failed()
        consumed = outcome.claim(prior, KEY)
        self.assertEqual(consumed["phase"], "redrive_claimed")
        self.assertEqual(consumed["wireHash"], prior["wireHash"])
        with self.assertRaises(ValueError):
            outcome.claim(consumed, KEY)
        second = outcome.transition(consumed, KEY, NEXT, "11", "begun")
        self.assertEqual(second["attempt"], 2)
        self.assertEqual(second["firstRunId"], "10")
        final = outcome.transition(second, KEY, NEXT, "11", "prewrite_failed")
        self.assertEqual(final["phase"], "failed_final")
        with self.assertRaises(ValueError):
            outcome.claim(final, KEY)

    def test_no_historical_or_partial_reset(self):
        for prior in (None, self.begin(), outcome.transition(self.begin(), KEY, SOURCE, "10", "mutation_started")):
            with self.assertRaises(ValueError):
                outcome.claim(prior, KEY)
        with self.assertRaises(ValueError):
            outcome.transition(None, KEY, SOURCE, "10", "prewrite_failed")
        partial = outcome.transition(self.begin(), KEY, SOURCE, "10", "mutation_started")
        with self.assertRaises(ValueError):
            outcome.transition(partial, KEY, SOURCE, "10", "prewrite_failed")
        with self.assertRaises(ValueError):
            outcome.transition(partial, KEY, SOURCE, "10", "begun")
        with self.assertRaises(ValueError):
            outcome.transition(partial, KEY, SOURCE, "10", "mutation_started")

    def test_wrong_event_run_source_and_replayed_old_run_fail(self):
        for key, source, run in (("e" * 64, SOURCE, "10"), (KEY, NEXT, "10"), (KEY, SOURCE, "11")):
            with self.assertRaises(ValueError):
                outcome.transition(self.begin(), key, source, run, "prewrite_failed")
        consumed = outcome.claim(self.failed(), KEY)
        for run in ("9", "10"):
            with self.assertRaises(ValueError):
                outcome.transition(consumed, KEY, SOURCE, run, "begun")
        self.assertEqual(outcome.transition(self.failed(), KEY, SOURCE, "10", "prewrite_failed"), self.failed())

    def test_transaction_consumes_exact_one_use_claim_and_no_source_writes(self):
        class DB:
            def __init__(self, row):
                self.row = row
                self.writes = []
            def read(self, tx, path, require_complete=False):
                if path != (outcome.COLLECTION, KEY) or not require_complete:
                    raise AssertionError("unexpected private path")
                return (None if self.row is None else SimpleNamespace(fields=self.row, version="v1"),)
            def write(self, path, value, **cas):
                return path, value, cas
            def transact(self, callback):
                result, changes = callback(object())
                for path, value, cas in changes:
                    if path != (outcome.COLLECTION, KEY):
                        raise AssertionError("source mutation forbidden")
                    self.writes.append((path, value, cas))
                    self.row = value
                return result
        db = DB(self.failed())
        for selector in (None, "", "wrong"):
            with self.assertRaises(ValueError):
                outcome.claim_verified_owner_redrive(db, selector, "exact")
        event = object()
        with patch.object(outcome, "_key", return_value=KEY), patch.object(outcome, "_current", return_value=event) as prove:
            self.assertIs(outcome.claim_verified_owner_redrive(db, STABLE, "exact"), event)
            self.assertEqual(len(db.writes), 1)
            self.assertEqual(db.writes[0][2], {"version": "v1"})
            self.assertEqual(prove.call_args.kwargs, {"expected_stable": STABLE})
            with self.assertRaises(ValueError):
                outcome.claim_verified_owner_redrive(db, STABLE, "exact")
        for row in (None, self.begin(), outcome.transition(self.begin(), KEY, SOURCE, "10", "mutation_started")):
            db = DB(row)
            with patch.object(outcome, "_key", return_value=KEY), patch.object(outcome, "_current", return_value=event):
                with self.assertRaises(ValueError):
                    outcome.claim_verified_owner_redrive(db, STABLE, "exact")
            self.assertEqual(db.writes, [])
        db = DB(self.failed())
        with patch.object(outcome, "_key", return_value=KEY), patch.object(outcome, "_current", side_effect=ValueError("stale or foreign")):
            with self.assertRaises(ValueError):
                outcome.claim_verified_owner_redrive(db, STABLE, "exact")
            with self.assertRaises(ValueError):
                outcome.record_verified_workflow_phase(db, "exact", SOURCE, "10", "prewrite_failed")
        self.assertEqual(db.writes, [])


class ExactDiamondOutcomeTest(unittest.TestCase):
    class DB:
        def __init__(self, row):
            self.row = row
            self.writes = []
            self.read_only = []
        def read(self, tx, path, require_complete=False):
            if path != (outcome.COLLECTION, KEY) or not require_complete:
                raise AssertionError("unexpected path")
            return (None if self.row is None else SimpleNamespace(fields=self.row, version="v1"),)
        def write(self, path, value, **cas):
            return path, value, cas
        def transact(self, callback, read_only=False):
            self.read_only.append(read_only)
            result, changes = callback(object())
            if read_only and changes:
                raise AssertionError("prewrite proof mutated")
            for path, value, cas in changes:
                if path != (outcome.COLLECTION, KEY):
                    raise AssertionError("source mutation forbidden")
                self.writes.append((path, value, cas))
                self.row = value
            return result

    def test_prewrite_auth_is_exact_read_only_and_never_a_mutation_grant(self):
        prior = outcome.transition(None, KEY, SOURCE, "10", "begun")
        failed = outcome.transition(prior, KEY, SOURCE, "10", "prewrite_failed")
        mutation = outcome.transition(prior, KEY, SOURCE, "10", "mutation_started")
        with patch.object(outcome, "_key", return_value=KEY), patch.object(outcome, "_current", return_value=object()):
            for row in (prior, failed):
                db = self.DB(row)
                self.assertTrue(outcome.verify_prewrite_failure_grant(db, "exact", SOURCE, "10"))
                self.assertEqual(db.read_only, [True])
                self.assertEqual(db.writes, [])
            for row, src, run in ((None, SOURCE, "10"), (mutation, SOURCE, "10"),
                                  (prior, NEXT, "10"), (prior, SOURCE, "11")):
                db = self.DB(row)
                with self.assertRaises(ValueError):
                    outcome.verify_prewrite_failure_grant(db, "exact", src, run)
                self.assertEqual(db.writes, [])
        db = self.DB(prior)
        with patch.object(outcome, "_key", return_value=KEY), patch.object(outcome, "_current", side_effect=ValueError("foreign or stale")):
            with self.assertRaises(ValueError):
                outcome.verify_prewrite_failure_grant(db, "exact", SOURCE, "10")
        self.assertEqual(db.writes, [])

    def test_exact_terminal_begun_claim_is_once_and_pins_next_source(self):
        prior = outcome.transition(None, KEY, outcome.DIAMOND_SOURCE, outcome.DIAMOND_RUN_ID, "begun")
        next_run = str(int(outcome.DIAMOND_RUN_ID) + 1)
        event = object()
        with patch.object(outcome, "_key", return_value=KEY), patch.object(outcome, "DIAMOND_WIRE_KEY", KEY), patch.object(outcome, "_current", return_value=event) as current:
            db = self.DB(prior)
            self.assertIs(outcome.claim_verified_diamond_owner_redrive(db, STABLE, "exact", NEXT), event)
            self.assertEqual(current.call_args.kwargs, {"expected_stable": STABLE})
            self.assertEqual(len(db.writes), 1)
            self.assertEqual(db.writes[0][2], {"version": "v1"})
            self.assertEqual(db.row, prior | {"phase": "redrive_claimed", "diamondNextSource": NEXT})
            with self.assertRaises(ValueError):
                outcome.claim_verified_diamond_owner_redrive(db, STABLE, "exact", NEXT)
            with self.assertRaises(ValueError):
                outcome.transition(db.row, KEY, SOURCE, next_run, "begun")
            begun = outcome.transition(db.row, KEY, NEXT, next_run, "begun")
            self.assertEqual(begun["attempt"], 2)
            self.assertEqual(outcome.transition(begun, KEY, NEXT, next_run, "prewrite_failed")["phase"], "failed_final")
            for row in (None, prior | {"phase": "mutation_started"}, prior | {"phase": "prewrite_failed"},
                        prior | {"firstRunId": "10", "runId": "10"}):
                blocked = self.DB(row)
                with self.assertRaises(ValueError):
                    outcome.claim_verified_diamond_owner_redrive(blocked, STABLE, "exact", NEXT)
                self.assertEqual(blocked.writes, [])
            blocked = self.DB(prior)
            with self.assertRaises(ValueError):
                outcome.claim_verified_diamond_owner_redrive(blocked, STABLE, "exact", outcome.DIAMOND_SOURCE)
            self.assertEqual(blocked.writes, [])
        with patch.object(outcome, "_key", return_value="f" * 64), patch.object(outcome, "DIAMOND_WIRE_KEY", KEY):
            with self.assertRaises(ValueError):
                outcome.claim_verified_diamond_owner_redrive(self.DB(prior), STABLE, "other", NEXT)
        db = self.DB(prior)
        with patch.object(outcome, "_key", return_value=KEY), patch.object(outcome, "DIAMOND_WIRE_KEY", KEY), patch.object(outcome, "_current", side_effect=ValueError("stale")):
            with self.assertRaises(ValueError):
                outcome.claim_verified_diamond_owner_redrive(db, STABLE, "exact", NEXT)
        self.assertEqual(db.writes, [])


if __name__ == "__main__":
    unittest.main()
