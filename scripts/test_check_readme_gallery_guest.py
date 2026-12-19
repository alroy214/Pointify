import importlib.util
import json
import pathlib
import unittest
from email.message import Message
from unittest.mock import MagicMock, Mock


script = pathlib.Path(__file__).with_name("check-readme-gallery-guest.py")
spec = importlib.util.spec_from_file_location("gallery_guest", script)
guest = importlib.util.module_from_spec(spec)
spec.loader.exec_module(guest)


def row(name, created, status="published"):
    return {
        "readTime": "2026-12-16T02:00:00.123456Z",
        "document": {
            "name": guest.DATABASE + "/designs/" + name,
            "fields": {
                "status": {"stringValue": status},
                "createdAt": {"timestampValue": created},
            },
        },
    }


def body(*rows):
    return json.dumps(rows).encode()


class PreviewGuestProofTest(unittest.TestCase):
    def test_exact_query_is_credential_free_bounded_and_projected(self):
        request = guest.request()
        query = json.loads(request.data)["structuredQuery"]
        self.assertEqual(request.full_url, guest.URL)
        self.assertEqual(request.get_method(), "POST")
        self.assertFalse(request.has_header("Authorization"))
        self.assertEqual(query["limit"], 3)
        self.assertEqual(query["from"], [{"collectionId": "designs"}])
        self.assertEqual(
            [field["fieldPath"] for field in query["select"]["fields"]],
            ["status", "createdAt"],
        )
        self.assertEqual(
            query["where"]["fieldFilter"]["value"],
            {"stringValue": "published"},
        )
        self.assertEqual(
            query["orderBy"],
            [{"field": {"fieldPath": field}, "direction": "DESCENDING"}
             for field in ("createdAt", "__name__")],
        )

    def test_vector_publication_cannot_be_after_query_read_time(self):
        candidate = row("fixture", "2026-12-16T02:00:00.123456001Z")
        fields = candidate["document"]["fields"]
        fields["publishedAt"] = fields.pop("createdAt")
        with self.assertRaises(guest.Unavailable):
            guest.vector_candidates(body(candidate))
        fields["publishedAt"]["timestampValue"] = "2026-12-16T02:00:00.123456000Z"
        self.assertEqual(len(guest.vector_candidates(body(candidate))), 1)

    def test_gallery_query_does_not_rank_by_legacy_draft_or_edit_time(self):
        query = guest.vector_publication_query()
        self.assertEqual(query["limit"], 3)
        self.assertEqual(query["select"]["fields"], [
            {"fieldPath": "status"}, {"fieldPath": "publishedAt"},
        ])
        self.assertEqual(query["where"]["fieldFilter"]["value"], {"stringValue": "published"})
        self.assertEqual(query["orderBy"], [
            {"field": {"fieldPath": field}, "direction": "DESCENDING"}
            for field in ("publishedAt", "__name__")
        ])

    def test_two_visible_and_empty_are_distinct_successes(self):
        self.assertEqual(guest.count_public_rows(body(
            row("fixture_b", "2026-12-16T01:00:00.000000002Z"),
            row("fixture_a", "2026-12-16T01:00:00.000000001Z"),
        )), 2)
        self.assertEqual(guest.count_public_rows(body(
            {"readTime": "2026-12-16T02:00:00Z"},
        )), 0)

    def test_exact_ties_require_descending_document_name(self):
        left = row("fixture_b", "2026-12-16T01:00:00Z")
        right = row("fixture_a", "2026-12-16T01:00:00Z")
        self.assertEqual(guest.count_public_rows(body(left, right)), 2)
        with self.assertRaises(guest.Unavailable):
            guest.count_public_rows(body(right, left))
        with self.assertRaises(guest.Unavailable):
            guest.count_public_rows(body(left, left))

    def test_hidden_invalid_order_and_unexpected_fields_fail_closed(self):
        time = "2026-12-16T01:00:00Z"
        private = row("fixture", time)
        private["document"]["fields"]["unexpected"] = {"stringValue": "synthetic"}
        for payload in (
            body(row("fixture", time, "hidden")),
            body(row("fixture", "2026-02-30T01:00:00Z")),
            body(row("old", "2026-12-15T01:00:00Z"), row("new", time)),
            body(private),
            body({"error": {"status": "PERMISSION_DENIED"}}),
            b"",
        ):
            with self.assertRaises(guest.Unavailable):
                guest.count_public_rows(payload)

    def test_ambiguous_status_and_early_completion_fail_closed(self):
        stamp = "2026-12-16T01:00:00Z"
        duplicate = body(row("fixture", stamp)).replace(
            b'"status": {"stringValue": "published"}',
            b'"status": {"stringValue": "hidden"}, "status": {"stringValue": "published"}',
        )
        self.assertIn(b'"hidden"', duplicate)
        with self.assertRaises(guest.Unavailable):
            guest.count_public_rows(duplicate)
        with self.assertRaises(guest.Unavailable):
            guest.count_public_rows(body(
                dict(row("fixture_b", stamp), done=True), row("fixture_a", stamp),
            ))

    def test_bounded_response_no_retry_on_timeout_or_invalid_status(self):
        opener = Mock()
        opener.open.side_effect = TimeoutError()
        with self.assertRaises(guest.Unavailable):
            guest.check_preview(opener)
        opener.open.assert_called_once()

        opener = Mock()
        opener.open.return_value = MagicMock()
        response = opener.open.return_value.__enter__.return_value
        response.status = 403
        response.headers = Message()
        response.headers["Content-Type"] = "application/json"
        with self.assertRaises(guest.Unavailable):
            guest.check_preview(opener)
        response.read.assert_not_called()

        response.status = 200
        response.read.return_value = b"x" * (guest.MAX_BYTES + 1)
        with self.assertRaises(guest.Unavailable):
            guest.check_preview(opener)
        response.read.assert_called_once_with(guest.MAX_BYTES + 1)


class GalleryOrderTest(unittest.TestCase):

    def test_wire_candidates_feed_the_same_ordering(self):
        ident = "a" * 64
        e = {"id": ident, "mime": "image/png", "sha256": "b" * 64,
             "hotspotX": 0, "hotspotY": .25, "publishedAt": "2026-12-17T03:00:00Z"}
        public = row("first", "2026-12-17T04:00:00Z")
        public["readTime"] = "2026-12-17T04:00:00.123456Z"
        fields = public["document"]["fields"]
        fields["publishedAt"] = fields.pop("createdAt")
        vectors = guest.vector_candidates(body(public))
        experts = guest.expert_candidates(json.dumps({"items": [e]}).encode())
        self.assertEqual(guest.latest_public_three(vectors, experts),
                         [("vector", "first"), ("expert", ident)])
        del e["publishedAt"]
        with self.assertRaises(guest.Unavailable):
            guest.expert_candidates(json.dumps({"items": [e]}).encode())

    def test_draft_or_restore_time_is_never_a_publication_candidate(self):
        legacy = row("legacy", "2026-12-17T05:00:00Z")
        self.assertEqual(guest.count_public_rows(body(legacy)), 1)
        with self.assertRaises(guest.Unavailable):
            guest.vector_candidates(body(legacy))
        fields = legacy["document"]["fields"]
        fields["updatedAt"] = fields.pop("createdAt")
        with self.assertRaises(guest.Unavailable):
            guest.vector_candidates(body(legacy))

    def test_newest_three_cross_source_with_fractional_precision(self):
        a = [("older", "2026-12-17T02:00:00Z"), ("newest", "2026-12-17T04:00:00.000000001Z")]
        b = [("third", "2026-12-17T03:01:00Z"), ("second", "2026-12-17T04:00:00Z")]
        self.assertEqual(guest.latest_public_three(a, b),
                         [("vector", "newest"), ("expert", "second"), ("expert", "third")])

    def test_stable_ties_and_separate_namespaces(self):
        t = "2026-12-17T02:00:00.100Z"
        a, b = [("z", t), ("x", t)], [("z", t)]
        self.assertEqual(guest.latest_public_three(a, b), guest.latest_public_three(list(reversed(a)), b))
        self.assertCountEqual(guest.latest_public_three(a, b),
                              [("vector", "z"), ("vector", "x"), ("expert", "z")])

    def test_unknown_source_is_not_an_empty_catalog(self):
        with self.assertRaises(ValueError):
            guest.latest_public_three([], None)
        self.assertEqual(guest.latest_public_three([], []), [])

    def test_missing_or_invalid_publication_time_never_guessed(self):
        for invalid in (None, "2026-20-17T02:00:00Z"):
            with self.subTest(invalid=invalid), self.assertRaises(guest.Unavailable):
                guest.latest_public_three([], [("old", invalid)])

    def test_duplicate_aborts_instead_of_overcounting(self):
        row = ("same", "2026-12-17T02:00:00Z")
        with self.assertRaises(ValueError):
            guest.latest_public_three([row, row], [])


class ExpertOrderedScanTest(unittest.TestCase):
    def test_reaches_older_visible_rows_and_stops_after_three(self):
        ts = "2026-12-17T02:00:00Z"
        hidden = [(f"{i:064x}", ts, False) for i in range(99, 79, -1)]
        visible = [(f"{i:064x}", ts, True) for i in (79, 78, 77)]
        read = Mock(side_effect=[(hidden, False), (visible, False)])
        self.assertEqual(guest.scan_expert_latest(read), [row[:2] for row in visible])
        self.assertEqual(read.call_args_list[1].args, ((guest.checked_timestamp(ts), hidden[-1][0]), 20))
        self.assertEqual(read.call_count, 2)

    def test_short_result_requires_exhaustion_and_bounds_fail_closed(self):
        ts = "2026-12-17T02:00:00Z"
        source = [(f"{1000-i:064x}", ts, i == 0) for i in range(10)]
        read = Mock(side_effect=[([row], False) for row in source])
        with self.assertRaises(guest.Unavailable):
            guest.scan_expert_latest(read)
        self.assertEqual(read.call_count, 10)
        self.assertEqual(guest.scan_expert_latest(Mock(return_value=([source[0]], True))), [source[0][:2]])

    def test_duplicate_or_out_of_order_is_not_a_complete_result(self):
        ts = "2026-12-17T02:00:00Z"
        previous = ("a"*64, ts, True)
        for invalid in (previous, ("b"*64, ts, True)):
            read = Mock(side_effect=[([previous], False), ([invalid], True)])
            with self.subTest(invalid=invalid), self.assertRaises(guest.Unavailable):
                guest.scan_expert_latest(read)


if __name__ == "__main__":
    unittest.main()
