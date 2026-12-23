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

class DormantRepairPlanTest(unittest.TestCase):
    def setUp(self):
        self.env = {"HTTP_AUTHORIZATION": "synthetic", "HTTP_X_POINTIFY_RUN_ID": "12345",
                    "HTTP_X_POINTIFY_RUN_ATTEMPT": "1"}
        self.now = [100.0]
        self.lane = review.DormantLegacyRepair(clock=lambda: self.now[0])
        self.db = FakeDB()
        self.db.tx = "read"
        self.candidate = review._witness(witness(self.db, "read", "fake_owner_4"), "fake_owner_4")
        self.counts = {"schema": 1, "witnessed": 1, "missing": 1, "outsideApproved": 1, "captions": ["Pointer 4"]}
        self.factory = Mock(return_value=self.db)
        self.catalog = Mock()

    def prepare(self):
        return self.lane.prepare(self.env, object(), self.catalog, IDS)

    def apply(self, env=None, reader=witness):
        return self.lane.apply(self.env if env is None else env, object(), self.catalog, IDS,
                               self.factory, None, read_witness=reader, render_png=png)

    def test_exact_create_once_and_wrong_attempt_cannot_consume(self):
        with patch.object(review, "_verify", return_value=True) as verify, \
                patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))):
            self.assertEqual(self.counts, self.prepare())
            self.assertNotIn(self.candidate.profile.hex(), repr(self.lane._plan))
            with self.assertRaises(Unavailable):
                self.apply(dict(self.env, HTTP_X_POINTIFY_RUN_ATTEMPT="2"))
            self.factory.assert_not_called()
            self.assertEqual(1, self.apply())
            self.assertEqual(review.APPLY_AUDIENCE, verify.call_args.kwargs["audience"])
            self.assertEqual(review.APPLY_ENVIRONMENT, verify.call_args.kwargs["required"]["environment"])
            self.assertEqual(1, len(self.db.commits))
            path, fields, exists = self.db.commits[0][0]
            self.assertEqual(review._path(self.candidate), path)
            self.assertFalse(exists)
            self.assertEqual(self.candidate.profile, fields["profile"])
            with self.assertRaises(Unavailable):
                self.apply()
            with self.assertRaises(Unavailable):
                self.prepare()
            self.assertEqual(1, len(self.db.commits))

    def test_stale_set_expiry_and_signed_scope_fail_before_writer(self):
        from dataclasses import replace
        changed = replace(self.candidate, source_version="2026-01-03T12:01:01Z")
        for case in ("changed", "expired", "unsigned"):
            self.lane = review.DormantLegacyRepair(clock=lambda: self.now[0])
            with patch.object(review, "_verify", return_value=True) as verify, \
                    patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))) as current:
                self.prepare()
                if case == "changed":
                    current.return_value = self.counts, (changed,)
                elif case == "expired":
                    self.now[0] += 301
                else:
                    verify.return_value = False
                with self.assertRaises(Unavailable):
                    self.apply()
                self.factory.assert_not_called()
                self.assertEqual([], self.db.commits)

    def test_last_transaction_visibility_or_existing_sidecar_aborts_without_overwrite(self):
        for case in ("hidden", "revision", "existing"):
            self.lane = review.DormantLegacyRepair(clock=lambda: self.now[0])
            self.db = FakeDB()
            self.factory = Mock(return_value=self.db)
            def changed(db, tx, selector):
                if case == "hidden":
                    raise Unavailable()
                value = witness(db, tx, selector)
                if case == "revision":
                    value.source_version = "2026-01-03T12:01:01Z"
                return value
            if case == "existing":
                self.db.docs[review._path(self.candidate)] = SimpleNamespace(fields={"sentinel": 1})
            with patch.object(review, "_verify", return_value=True), \
                    patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))):
                self.prepare()
                snapshot = dict(self.db.docs)
                with self.assertRaises((Unavailable, InvalidAsset)):
                    self.apply(reader=changed)
                self.assertEqual(snapshot, self.db.docs)
                self.assertEqual([], self.db.commits)
                with self.assertRaises(Unavailable):
                    self.apply()

