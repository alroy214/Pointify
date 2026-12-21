"""Private legacy witness capacity classification on the unchanged fail-closed read."""
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import firebase_library_visibility_review as review


class RegularLegacyWitnessDiagnosticTest(unittest.TestCase):
    def test_only_successfully_witnessed_overflow_gets_capacity_reason(self):
        row = SimpleNamespace(name="synthetic/designs/next")
        config = SimpleNamespace(fields={"enabled": True, "publicReadEnabled": True})

        class DB:
            prefix = review.PREFIX

            def read(self, tx, *paths, **kwargs):
                if paths[0][0] == "config":
                    return config, config
                return (None,)

        def scan(db, tx, collection, check):
            return [row] if collection == "designs" else []

        for verified in (True, False):
            with self.subTest(verified=verified):
                reasons = []
                at_capacity = {f"fixture-{i}": object() for i in range(review.MAX_LEGACY_CURRENT)}
                witness = {"return_value": object()} if verified else {"side_effect": review.Unavailable()}
                with patch.object(review, "_transaction", return_value=True), \
                     patch.object(review, "_scan", side_effect=scan), \
                     patch.object(review, "read_legacy_public_regular_witness", **witness):
                    with self.assertRaises(review.Unavailable) as failure:
                        review._review_visible_sources(
                            DB(), "synthetic-transaction", lambda: None,
                            legacy_witnesses=at_capacity,
                            note=lambda phase, reason=None: reasons.append((phase, reason)),
                        )
                self.assertEqual(failure.exception.args, ())
                self.assertEqual(len(at_capacity), review.MAX_LEGACY_CURRENT)
                self.assertEqual(
                    [reason for _, reason in reasons if reason],
                    ["regular-legacy-witness-capacity"] if verified else [],
                )
