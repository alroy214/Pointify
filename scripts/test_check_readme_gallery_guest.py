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


if __name__ == "__main__":
    unittest.main()
