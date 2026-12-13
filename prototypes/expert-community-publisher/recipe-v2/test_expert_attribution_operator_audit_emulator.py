"""Disposable Firestore cases, aggregate contract never returns identifiers."""
from hashlib import sha256
import os
import unittest
from unittest.mock import patch

from expert_attribution_operator_audit import AttributionAudit, audit_demo
import test_legacy_expert_attribution_emulator as fixture


@unittest.skipUnless(os.environ.get("FIRESTORE_EMULATOR_HOST"), "disposable demo Firestore only")
class AttributionAuditTests(unittest.TestCase):
    setUp = fixture.AttributionEmulatorTest.setUp
    put = fixture.AttributionEmulatorTest.put
    seed = fixture.AttributionEmulatorTest.seed

    def inspect(self):
        request = self.db.request
        ids = set()
        def guard(method, suffix, body=None):
            self.assertIn(suffix, {":runQuery", ":batchGet", ":beginTransaction", ":rollback"})
            if suffix == ":beginTransaction":
                self.assertEqual(body["options"], {"readOnly": {}})
            if suffix in {":runQuery", ":batchGet"}:
                ids.add(body["transaction"])
                self.assertNotIn("payload", str(body))
            return request(method, suffix, body)
        self.db.request = guard
        try:
            result = audit_demo(self.db)
        finally:
            self.db.request = request
        self.assertEqual(len(ids), 1)
        return result

    def test_exact_aggregate_classes_and_role_generation(self):
        owner = sha256(b"subject_fixture").hexdigest()
        a, _, _ = self.seed("subject_fixture", public_overrides={"ownerKey": owner})
        b, _, _ = self.seed("legacy_fixture", job_overrides={"provider": "backup", "generation": 2})
        c, _, _ = self.seed("mismatched_fixture", public_overrides={"ownerKey": owner})
        d, _, _ = self.seed("unknown_fixture", job=False)
        e, _, _ = self.seed("backup_generation_one", job_overrides={"provider": "backup", "generation": 1},
                             public_overrides={"ownerKey": sha256(b"backup_generation_one").hexdigest()})
        result = self.inspect()
        self.assertEqual(result, AttributionAudit("complete_demo_inventory", 5, 2, 1, 1, 1, 2,
                        (("backup_generation_1", 1), ("backup_generation_2", 1), ("primary_generation_1", 1))))
        for internal in (a, b, c, d, e, owner, "subject_fixture", "legacy_fixture"):
            self.assertNotIn(internal, repr(result))

    def test_exhausts_multiple_keyset_pages_and_aborts_without_partial_totals(self):
        for i in range(11):
            self.seed(f"unresolved_fixture_{i}", job=False, review=False, recipe=False)
        result = self.inspect()
        self.assertEqual((result.total, result.unknown, result.missing_owner_key), (11, 11, 11))
        with patch("expert_attribution_operator_audit.MAX_PAGES", 1):
            self.assertEqual(self.inspect(), AttributionAudit("incomplete_inventory"))

    def test_illegal_role_generation_combination_is_mismatch_not_parity(self):
        self.seed(job_overrides={"provider": "primary", "generation": 2})
        result = self.inspect()
        self.assertEqual((result.total, result.mismatched), (1, 1))
        self.assertTrue(all(number == 0 for _, number in result.generations))

    def test_unknown_path_aborts_instead_of_publishing_partial_results(self):
        self.put(("expertV2PublicMedia", "noncanonical_fixture"), {"status": "published"})
        self.assertEqual(self.inspect(), AttributionAudit("incomplete_inventory"))

    def test_cli_emits_only_aggregate_even_without_demo_environment(self):
        from contextlib import redirect_stdout
        from io import StringIO
        import json
        from expert_attribution_operator_audit import main

        self.seed("synthetic_no_expose", job=False)
        with redirect_stdout(StringIO()) as out:
            self.assertEqual(main(), 0)
        report = json.loads(out.getvalue())
        self.assertEqual(report["unknown"], 1)
        self.assertNotIn("synthetic_no_expose", out.getvalue())
        with patch.dict(os.environ, {"FIRESTORE_EMULATOR_HOST": "remote.invalid:8972"}):
            with redirect_stdout(StringIO()) as out:
                self.assertEqual(main(), 2)
        self.assertEqual(json.loads(out.getvalue())["status"], "isolated_demo_required")
