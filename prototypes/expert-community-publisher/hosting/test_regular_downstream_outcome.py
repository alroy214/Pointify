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


if __name__ == "__main__":
    unittest.main()
