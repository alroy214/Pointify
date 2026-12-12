"""Harness tests use a fake parser; they do not measure model quality."""
import json
import subprocess
import unittest
from unittest.mock import patch

import benchmark


class BenchmarkTest(unittest.TestCase):
    def test_corpus_is_unique_and_complete(self):
        cases = json.loads((benchmark.HERE / "cases.json").read_text(encoding="utf-8"))
        self.assertEqual(30, len(cases))
        self.assertEqual(30, len({case["id"] for case in cases}))
        for case in cases:
            self.assertTrue(case["description"])
            self.assertTrue(case["expected"])

    def test_parser_rejection_is_not_semantic_success(self):
        with patch("benchmark.subprocess.run", return_value=subprocess.CompletedProcess([], 0, "")):
            self.assertEqual((False, False, None), benchmark.assess("bad", ["parser"], {}))

    def test_valid_but_wrong_answer_is_not_semantic_success(self):
        result = subprocess.CompletedProcess([], 0, '{"shape":"Ring"}')
        with patch("benchmark.subprocess.run", return_value=result):
            self.assertEqual((True, False, {"shape":"Ring"}),
                             benchmark.assess("raw", ["parser"], {"shape":"Arrow"}))

    def test_float_rounding_is_not_a_semantic_failure(self):
        result = subprocess.CompletedProcess([], 0, '{"opacity":0.10000000149}')
        with patch("benchmark.subprocess.run", return_value=result):
            self.assertEqual((True, True), benchmark.assess("raw", ["parser"], {"opacity":0.1})[:2])

    def test_boolean_is_not_a_number(self):
        result = subprocess.CompletedProcess([], 0, '{"sizeDp":true}')
        with patch("benchmark.subprocess.run", return_value=result):
            self.assertEqual((True, False), benchmark.assess("raw", ["parser"], {"sizeDp":1})[:2])

    def test_non_object_parser_output_is_rejected(self):
        result = subprocess.CompletedProcess([], 0, '[]')
        with patch("benchmark.subprocess.run", return_value=result):
            self.assertEqual((False, False, None), benchmark.assess("raw", ["parser"], {}))


if __name__ == "__main__":
    unittest.main()
