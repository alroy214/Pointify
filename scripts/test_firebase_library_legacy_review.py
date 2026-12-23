import json
from time import monotonic
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from firebase_gallery_catalog import Unavailable
from firebase_gallery_vector import Unavailable as InvalidAsset
from firestore_server import gallery_deadline_scope
import firebase_library_legacy_review as review
from test_firebase_library_legacy_assets import FakeDB, IDS, witness, png
from firebase_library_legacy_assets import persist_reviewed_legacy_regular_batch


class ProtectedLegacyReviewTest(unittest.TestCase):
    def request(self, app, **overrides):
        env = {"PATH_INFO": review.ROUTE, "REQUEST_METHOD": "GET", "HTTP_AUTHORIZATION": "synthetic",
               "HTTP_X_POINTIFY_RUN_ID": "12345", "HTTP_X_POINTIFY_RUN_ATTEMPT": "1"} | overrides
        status = []
        body = b"".join(app(env, lambda value, headers: status.append((value, dict(headers)))))
        return status[0], json.loads(body)

    def test_route_is_disabled_and_exact_signed_owner_claims_are_required(self):
        fetch = Mock(return_value={"schema": 1, "witnessed": 1, "missing": 1, "outsideApproved": 1, "captions": ["Vector"]})
        disabled = review.make_review(lambda: None, json.dumps(IDS), review=fetch)
        self.assertEqual("404 Not Found", self.request(disabled)[0][0])
        enabled = review.make_review(lambda: None, json.dumps(IDS), enabled=True, jwks=object(), review=fetch)
        with patch.object(review, "_verify", return_value=False) as check:
            self.assertEqual("403 Forbidden", self.request(enabled)[0][0])
            claims = check.call_args.kwargs["required"]
            self.assertEqual("12345", claims["run_id"])
            self.assertEqual("1", claims["run_attempt"])
            self.assertEqual(review.WORKFLOW, claims["workflow_ref"])
            self.assertEqual(review.MIGRATION_CLAIMS["actor_id"], claims["actor_id"])
            self.assertEqual(review.AUDIENCE, check.call_args.kwargs["audience"])
        fetch.assert_not_called()
        with patch.object(review, "_verify", return_value=True):
            for env in ({"REQUEST_METHOD": "POST"}, {"QUERY_STRING": "selector=synthetic"},
                        {"CONTENT_LENGTH": "2"}, {"HTTP_X_POINTIFY_RUN_ID": "0"}):
                self.assertTrue(self.request(enabled, **env)[0][0].startswith("4"))
            fetch.assert_not_called()
            (status, headers), value = self.request(enabled)
            self.assertEqual("200 OK", status)
            self.assertEqual("no-store", headers["Cache-Control"])
            self.assertEqual(fetch.return_value, value)
            fetch.assert_called_once()
            fetch.return_value = dict(value, captions=["private synthetic label"])
            self.assertEqual("503 Service Unavailable", self.request(enabled)[0][0])

    def test_read_review_counts_only_exact_missing_and_checks_both_guest_barriers(self):
        initial, final = FakeDB(), FakeDB()
        persist_reviewed_legacy_regular_batch(final, IDS, read_witness=witness, render_png=png)
        prior = len(final.commits)
        identifiers = (*IDS, "fake_owner_4")
        deadline = monotonic() + 45
        for db in (initial, final):
            db.catalog_snapshot = True
            db.read_deadline = deadline - 5
        final.tx = "read"
        values = {
            key: (SimpleNamespace(fields={"title": "Pointer 4" if key == identifiers[-1] else "untrusted synthetic text"}, identifier=key),
                  witness(final, "read", key)) for key in identifiers
        }

        def fill(_db, _tx, _check, *, legacy_witnesses, **_kwargs):
            legacy_witnesses.update(values)
            return {}

        def post(source, **_kwargs):
            return values[source.identifier][1]

        with gallery_deadline_scope(deadline), \
                patch.object(review, "_discover_guest_scope", return_value=(identifiers, {})), \
                patch.object(review, "_guest_barrier", return_value=({}, {})) as guest, \
                patch.object(review, "_review_visible_sources", side_effect=fill), \
                patch.object(review, "verify_legacy_public_guest", side_effect=post) as verify:
            factory = Mock(side_effect=[initial, final])
            result = review.review_missing(factory, IDS)
            self.assertEqual({"schema": 1, "witnessed": 4, "missing": 1, "outsideApproved": 1,
                              "captions": ["Pointer 4"]}, result)
            self.assertEqual(2, factory.call_count)
            self.assertEqual(2, guest.call_count)
            self.assertEqual(4, verify.call_count)
            verify.side_effect = None
            verify.return_value = object()
            with self.assertRaises(Unavailable):
                review.review_missing(Mock(side_effect=[initial, final]), IDS)
        self.assertEqual(prior, len(final.commits))

    def test_mismatch_and_incomplete_reads_are_not_missing_candidates(self):
        db = FakeDB()
        persist_reviewed_legacy_regular_batch(db, IDS, read_witness=witness, render_png=png)
        db.tx = "read"
        values = {key: (SimpleNamespace(fields={"title": "Vector"}), witness(db, "read", key)) for key in IDS}
        db.docs[next(iter(db.docs))].fields["pngSha256"] = "0" * 64
        with self.assertRaises(InvalidAsset):
            review._review_rows(db, "read", values, IDS, lambda: None)
        with patch.object(db, "read", return_value=()):
            with self.assertRaises(Unavailable):
                review._review_rows(db, "read", values, IDS, lambda: None)
        self.assertEqual(1, len(db.commits))
