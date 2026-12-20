import unittest
from copy import deepcopy
from unittest.mock import patch

import firebase_library_source_snapshot as lib
import wait_gallery_operation as wait

NOW = "2026-12-20T01:00:00Z"
REG = "designs"
EXP = "expertV2PublicMedia"
EMPTY = [{"readTime": NOW}]
TX = "synthetic-transaction"


def row(collection, key, stamp=None):
    fields = {"status": {"stringValue": "published"}}
    if stamp is not None:
        fields["publishedAt"] = {"timestampValue": stamp}
    return {"readTime": NOW, "document": {
        "name": f"{lib.PREFIX}/{collection}/{key}", "fields": fields, "updateTime": NOW,
    }}


class FakeDb:
    prefix = lib.PREFIX

    def __init__(self, replies):
        self.responses = iter(replies)
        self.calls = []

    def transact(self, callback, *, read_only=False):
        assert read_only is True
        result, writes = callback(TX)
        assert writes == []
        return result

    def request(self, method, suffix, body):
        assert method == "POST" and suffix == ":runQuery"
        assert lib.allows_library_query(body)
        assert body["transaction"] == TX
        self.calls.append(deepcopy(body["structuredQuery"]))
        return next(self.responses)


class LibrarySnapshotTest(unittest.TestCase):
    def test_opt_in_short_pages_need_explicit_empty_and_same_tx(self):
        first = row(REG, "testA_1")
        later = row(REG, "testB_1", NOW)
        expert = row(EXP, "a" * 64)
        db = FakeDb(([first], [later], EMPTY, [expert], EMPTY))
        with self.assertRaises(lib.Unavailable):
            lib.review_library_source_snapshot(db)
        self.assertEqual([], db.calls)
        scan = lib.review_library_source_snapshot(db, enabled=True, clock=lambda: 0)
        self.assertEqual([None, NOW], [entry.published_at for entry in scan.regular])
        self.assertEqual(1, len(scan.expert))
        self.assertEqual(5, len(db.calls))
        for i, doc in ((1, first), (2, later), (4, expert)):
            self.assertEqual(db.calls[i]["startAt"], {
                "before": False, "values": [{"referenceValue": doc["document"]["name"]}]
            })
        self.assertNotIn("startAt", db.calls[3])

    def test_no_partial_result_on_budget_or_absent_terminal(self):
        first, later = row(REG, "testA_1"), row(REG, "testB_1")
        with patch.object(lib, "PAGE_LIMIT", 2), self.assertRaises(lib.Unavailable):
            lib.review_library_source_snapshot(FakeDb(([first], [later])), enabled=True, clock=lambda: 0)
        with self.assertRaises(lib.Unavailable):
            lib.review_library_source_snapshot(FakeDb(([first], [], EMPTY)), enabled=True, clock=lambda: 0)

    def test_rejects_cross_collection_nonadvancing_or_wrong_status(self):
        first = row(REG, "testA_1")
        wrong_status = row(REG, "testB_1")
        wrong_status["document"]["fields"]["status"]["stringValue"] = "hidden"
        for bad in [first, row(EXP, "a" * 64), wrong_status]:
            with self.subTest(bad=bad), self.assertRaises(lib.Unavailable):
                lib.review_library_source_snapshot(FakeDb(([first], [bad], EMPTY)), enabled=True, clock=lambda: 0)

    def test_refuses_malformed_and_deadline(self):
        missing_read_time = row(REG, "testA_1")
        del missing_read_time["readTime"]
        with self.assertRaises(lib.Unavailable):
            lib.review_library_source_snapshot(FakeDb(([missing_read_time], EMPTY)), enabled=True, clock=lambda: 0)
        ticks = iter([0, 0, lib.SECONDS])
        with self.assertRaises(lib.Unavailable):
            lib.review_library_source_snapshot(FakeDb((EMPTY, EMPTY)), enabled=True, clock=lambda: next(ticks))

    def test_existing_transport_restricts_library_shape_and_normal_path(self):
        token = "synthetic-test-token-placeholder"
        base = {"transaction": TX, "structuredQuery": lib._query(REG)}
        with patch.object(wait, "build_opener", side_effect=RuntimeError("transport allowed")) as opener:
            with self.assertRaises(ValueError):
                wait._read_only_firestore(token, prepare=True).request("POST", ":runQuery", base)
            self.assertEqual(0, opener.call_count)
            review = wait._read_only_firestore(token, library_review=True)
            for mismatch in (
                lib._query(REG, f"{lib.PREFIX}/{EXP}/" + "a" * 64),
                lib._query(REG) | {"offset": 1},
                lib._query(REG) | {"orderBy": [{"field": {"fieldPath": "publishedAt"}, "direction": "ASCENDING"}]},
            ):
                with self.assertRaises(ValueError):
                    review.request("POST", ":runQuery", base | {"structuredQuery": mismatch})
            with self.assertRaises(ValueError):
                review.request("POST", ":commit", {"transaction": TX})
            self.assertEqual(0, opener.call_count)
            with self.assertRaisesRegex(RuntimeError, "allowed"):
                review.request("POST", ":runQuery", base)
            self.assertEqual(1, opener.call_count)
