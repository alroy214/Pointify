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
        self.verifier = Mock()
        self.lane = self.new_lane()
        self.db = FakeDB()
        self.db.tx = "read"
        self.candidate = review._witness(witness(self.db, "read", "fake_owner_4"), "fake_owner_4")
        self.counts = {"schema": 1, "witnessed": 1, "missing": 1, "outsideApproved": 1, "captions": ["Pointer 4"]}
        self.factory = Mock(return_value=self.db)
        self.catalog = Mock()

    def new_lane(self):
        return review.DormantLegacyRepair(clock=lambda: self.now[0], verify_authorization=self.verifier)

    def prepare(self):
        result = self.lane.prepare(self.env, object(), self.catalog, IDS)
        plan = self.lane._plan  # Synthetic independent issuer fixture only.
        self.verifier.return_value = review.VerifiedRepairAuthorization(
            review._REPAIR_PURPOSE, plan.identity, plan.nonce, plan.revisions,
        )
        return result

    def apply(self, env=None, reader=witness, authorization="signed synthetic approval"):
        return self.lane.apply(self.env if env is None else env, object(), self.catalog, IDS,
                               self.factory, None, authorization=authorization, read_witness=reader, render_png=png)

    def test_exact_create_once_and_wrong_attempt_cannot_consume(self):
        with patch.object(review, "_verify", return_value=True) as verify, \
                patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))):
            self.assertEqual(self.counts, self.prepare())
            self.assertNotIn(self.candidate.profile.hex(), repr(self.lane._plan))
            with self.assertRaises(Unavailable):
                self.apply(dict(self.env, HTTP_X_POINTIFY_RUN_ATTEMPT="2"))
            self.factory.assert_not_called()
            self.assertEqual(1, self.apply())
            self.verifier.assert_called_once_with("signed synthetic approval")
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
            self.lane = self.new_lane()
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
            self.lane = self.new_lane()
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
    def test_new_set_requires_its_own_verified_exact_authorization(self):
        from dataclasses import replace
        for case in ("missing", "unverified", "old_scope", "wrong_member", "wrong_purpose", "wrong_run", "old_nonce"):
            self.lane = self.new_lane()
            self.verifier.reset_mock(side_effect=True, return_value=True)
            with patch.object(review, "_verify", return_value=True), \
                    patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))):
                self.prepare()
                claims = self.verifier.return_value
                approval = "signed synthetic approval"
                if case == "missing":
                    approval = None
                elif case == "unverified":
                    self.verifier.return_value = None
                elif case == "old_scope":
                    self.verifier.return_value = IDS
                elif case == "wrong_member":
                    wrong = replace(claims.revisions[0], source_id=IDS[0])
                    self.verifier.return_value = replace(claims, revisions=(wrong,))
                elif case == "wrong_purpose":
                    self.verifier.return_value = replace(claims, purpose="legacy-old-batch")
                elif case == "wrong_run":
                    self.verifier.return_value = replace(claims, identity=(*claims.identity[:-1], "2"))
                else:
                    self.verifier.return_value = replace(claims, nonce="0" * 64)
                with self.assertRaises(Unavailable):
                    self.apply(authorization=approval)
                self.factory.assert_not_called()
                self.assertEqual([], self.db.commits)

    def test_verifier_absence_and_reprepared_nonce_fail_closed(self):
        with patch.object(review, "_verify", return_value=True):
            self.lane = review.DormantLegacyRepair(clock=lambda: self.now[0])
            with patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))):
                self.prepare()
                with self.assertRaises(Unavailable):
                    self.apply()
            self.lane = self.new_lane()
            with patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))):
                self.prepare()
                old = self.verifier.return_value
            self.lane = self.new_lane()
            with patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))):
                self.prepare()
                self.assertNotEqual(old.nonce, self.verifier.return_value.nonce)
                self.verifier.return_value = old
                with self.assertRaises(Unavailable):
                    self.apply()
            self.factory.assert_not_called()
            self.assertEqual([], self.db.commits)

    def test_new_batch_is_never_larger_than_existing_cap(self):
        from dataclasses import replace
        too_many = tuple(review._witness(witness(self.db, "read", key), key) for key in (*IDS, "fake_owner_4"))
        counts = dict(self.counts, witnessed=len(too_many), missing=len(too_many), captions=["Vector"] * len(too_many))
        with patch.object(review, "_verify", return_value=True), \
                patch.object(self.lane, "_current_review", return_value=(counts, too_many)):
            with self.assertRaises(Unavailable):
                self.prepare()
        self.factory.assert_not_called()

class PinnedGithubCommitmentTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        # Real RS256 verification with ephemeral offline test keys only.
        from cryptography.hazmat.primitives.asymmetric import rsa
        cls.key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        cls.other_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)

    def setUp(self):
        self.sha = "a" * 40
        self.db = FakeDB()
        self.db.tx = "read"
        self.candidate = review._witness(witness(self.db, "read", "fake_owner_4"), "fake_owner_4")
        self.counts = {"schema": 1, "witnessed": 1, "missing": 1, "outsideApproved": 1, "captions": ["Pointer 4"]}
        self.reader = Mock()
        self.writer = Mock(return_value=self.db)
        self.keys = Mock()
        self.keys.get_signing_key.return_value = SimpleNamespace(key=self.key.public_key())
        self.lane = review.PinnedGithubLegacyRepair(self.sha, enabled=True)

    def bearer(self, audience, *, apply=False, change=None, key=None):
        import jwt
        from time import time
        now = int(time())
        claims = (review.APPLY_CLAIMS if apply else review.CLAIMS) | {
            "iss": "https://token.actions.githubusercontent.com", "aud": audience,
            "iat": now - 1, "nbf": now - 1, "exp": now + 120,
            "workflow_sha": self.sha, "sha": self.sha, "event_name": "workflow_dispatch",
            "run_id": "12345", "run_attempt": "1",
        } | (change or {})
        return "Bearer " + jwt.encode(claims, key or self.key, algorithm="RS256", headers={"kid": "synthetic-offline"})

    def env(self, *, apply=False, **kwargs):
        return {"HTTP_AUTHORIZATION": self.bearer(review.APPLY_AUDIENCE if apply else review.AUDIENCE, apply=apply, **kwargs),
                "HTTP_X_POINTIFY_RUN_ID": "12345", "HTTP_X_POINTIFY_RUN_ATTEMPT": "1"}

    def prepare(self):
        return self.lane.prepare(self.env(), self.keys, self.reader, IDS)

    def apply(self, approval):
        return self.lane.apply(self.env(apply=True), self.keys, self.reader, IDS, self.writer, None,
                               authorization=approval, read_witness=witness, render_png=png)

    def test_exact_pinned_signed_commitment_and_private_receipt(self):
        with patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))):
            result = self.prepare()
            self.assertEqual(set(self.counts) | {"commitment", "purpose", "expiresInSeconds"}, set(result))
            self.assertEqual(review._REPAIR_PURPOSE, result["purpose"])
            self.assertRegex(result["commitment"], r"^[a-f0-9]{64}$")
            serialized = json.dumps(result)
            self.assertNotIn(self.candidate.source_id, serialized)
            self.assertNotIn(self.candidate.profile_sha256, serialized)
            self.assertNotIn(self.lane._plan.nonce, serialized)
            approval = self.bearer(review.APPLY_AUDIENCE + ":commitment:" + result["commitment"], apply=True)
            self.assertEqual(1, self.apply(approval))
            self.assertEqual(1, len(self.db.commits))
            with self.assertRaises(Unavailable):
                self.apply(approval)

    def test_wrong_audience_scope_signature_or_nonce_never_writes(self):
        for case in ("base", "other_commitment", "review_env", "wrong_pin", "wrong_attempt", "other_key", "restart"):
            self.lane = review.PinnedGithubLegacyRepair(self.sha, enabled=True)
            with patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))):
                result = self.prepare()
                audience = review.APPLY_AUDIENCE + ":commitment:" + result["commitment"]
                if case == "base":
                    approval = self.bearer(review.APPLY_AUDIENCE, apply=True)
                elif case == "other_commitment":
                    approval = self.bearer(review.APPLY_AUDIENCE + ":commitment:" + "0" * 64, apply=True)
                elif case == "review_env":
                    approval = self.bearer(audience)
                elif case == "wrong_pin":
                    approval = self.bearer(audience, apply=True, change={"workflow_sha": "b" * 40})
                elif case == "wrong_attempt":
                    approval = self.bearer(audience, apply=True, change={"run_attempt": "2"})
                elif case == "other_key":
                    approval = self.bearer(audience, apply=True, key=self.other_key)
                else:
                    approval = self.bearer(audience, apply=True)
                    self.lane = review.PinnedGithubLegacyRepair(self.sha, enabled=True)
                    with patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))):
                        new_result = self.prepare()
                        self.assertNotEqual(result["commitment"], new_result["commitment"])
                with self.assertRaises(Unavailable):
                    self.apply(approval)
            self.writer.assert_not_called()
            self.assertEqual([], self.db.commits)

    def test_disabled_wrong_pin_and_retried_review_reject_before_catalog(self):
        for enabled, pin in ((False, self.sha), (True, "not-a-sha"), (True, "b" * 40)):
            lane = review.PinnedGithubLegacyRepair(pin, enabled=enabled)
            with patch.object(lane, "_current_review") as current:
                with self.assertRaises(Unavailable):
                    lane.prepare(self.env(), self.keys, self.reader, IDS)
                current.assert_not_called()
        retried = self.env(change={"run_attempt": "2"}) | {"HTTP_X_POINTIFY_RUN_ATTEMPT": "2"}
        with patch.object(self.lane, "_current_review") as current:
            with self.assertRaises(Unavailable):
                self.lane.prepare(retried, self.keys, self.reader, IDS)
            current.assert_not_called()

class ManualOwnerDispatchTest(unittest.TestCase):
    setUpClass = classmethod(PinnedGithubCommitmentTest.setUpClass.__func__)
    bearer = PinnedGithubCommitmentTest.bearer
    env = PinnedGithubCommitmentTest.env

    def setUp(self):
        PinnedGithubCommitmentTest.setUp(self)
        self.lane = review.ManualOwnerLegacyRepair(self.sha, enabled=True)

    def apply_bearer(self, audience, run="12346", **overrides):
        return self.bearer(audience, apply=True, change=review.MANUAL_APPLY_CLAIMS | {"run_id": run} | overrides)

    def apply(self, commitment, run="12346", token_run=None):
        auth = self.apply_bearer(review.MANUAL_APPLY_AUDIENCE, run)
        approval = self.apply_bearer(review.MANUAL_APPLY_AUDIENCE + ":commitment:" + commitment, token_run or run)
        env = {"HTTP_AUTHORIZATION": auth, "HTTP_X_POINTIFY_RUN_ID": run, "HTTP_X_POINTIFY_RUN_ATTEMPT": "1"}
        return self.lane.apply(env, self.keys, self.reader, IDS, self.writer, None, authorization=approval,
                               read_witness=witness, render_png=png)

    def test_distinct_owner_dispatch_binds_exact_prior_receipt(self):
        with patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))):
            receipt = self.lane.prepare(self.env(), self.keys, self.reader, IDS)
            with self.assertRaises(Unavailable):
                self.apply(receipt["commitment"], run="12345")
            self.writer.assert_not_called()
            self.assertEqual(1, self.apply(receipt["commitment"]))
            self.assertEqual(1, len(self.db.commits))
            with self.assertRaises(Unavailable):
                self.apply(receipt["commitment"])

    def test_wrong_commitment_or_second_run_signed_claim_aborts(self):
        for wrong in ("commitment", "run"):
            self.lane = review.ManualOwnerLegacyRepair(self.sha, enabled=True)
            with patch.object(self.lane, "_current_review", return_value=(self.counts, (self.candidate,))):
                receipt = self.lane.prepare(self.env(), self.keys, self.reader, IDS)
                with self.assertRaises(Unavailable):
                    self.apply("0" * 64 if wrong == "commitment" else receipt["commitment"], token_run="12347" if wrong == "run" else None)
            self.writer.assert_not_called()
            self.assertEqual([], self.db.commits)

    def test_wsgi_pair_default_off_and_exact_envelopes(self):
        from io import BytesIO
        from render_wsgi import create_render_wsgi
        lane = Mock()
        lane.prepare.return_value = self.counts | {"commitment": "a" * 64, "purpose": review._REPAIR_PURPOSE, "expiresInSeconds": 300}
        lane.apply.return_value = 1
        worker = Mock()
        fallback = Mock()
        def request(app, path, **updates):
            env = {"PATH_INFO": path, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": "2",
                   "wsgi.input": BytesIO(b"{}"), "HTTP_AUTHORIZATION": "test"} | updates
            statuses = []
            data = b"".join(app(env, lambda status, headers: statuses.append(status)))
            return statuses[0], json.loads(data)
        off = create_render_wsgi(worker, gallery=fallback)
        for path in (review.ROUTE, review.MANUAL_APPLY_ROUTE):
            self.assertEqual("404 Not Found", request(off, path)[0])
        fallback.assert_not_called()
        factory = review.make_manual_owner_repair(self.reader, self.writer, json.dumps(IDS), "b" * 64, self.sha,
                                                  enabled=True, jwks=self.keys, lane=lane)
        app = create_render_wsgi(worker, gallery=fallback, legacy_owner_repair=factory)
        self.assertEqual("400 Bad Request", request(app, review.ROUTE, QUERY_STRING="selector=bad")[0])
        self.assertEqual("400 Bad Request", request(app, review.MANUAL_APPLY_ROUTE)[0])
        lane.prepare.assert_not_called()
        lane.apply.assert_not_called()
        self.assertEqual("200 OK", request(app, review.ROUTE)[0])
        self.assertEqual(("200 OK", {"schema": 1, "created": 1}), request(app, review.MANUAL_APPLY_ROUTE,
                         HTTP_X_POINTIFY_REPAIR_AUTHORIZATION="test")[0:2])
        lane.prepare.assert_called_once()
        lane.apply.assert_called_once()

class RenderOwnerReviewBundleTest(unittest.TestCase):
    def test_render_curated_copy_stages_exact_review_module_and_imports(self):
        from pathlib import Path
        import subprocess
        import sys
        from tempfile import TemporaryDirectory

        repo = Path(__file__).resolve().parent.parent
        stage = (repo / "prototypes/expert-community-publisher/hosting/stage-preview.sh").read_text()
        render_section = stage.split('if [[ "$platform" == render ]]; then\n', 1)[1].split("\nfi\n", 1)[0]
        command = 'cp "$repo/scripts/firebase_library_legacy_review.py" "$dest/"'
        self.assertEqual(1, render_section.count(command))
        with TemporaryDirectory() as directory:
            target = Path(directory) / "firebase_library_legacy_review.py"
            subprocess.run(["bash", "-c", 'set -euo pipefail; repo=$1; dest=$2; ' + command,
                            "fixture", str(repo), directory], check=True)
            self.assertEqual((repo / "scripts" / target.name).read_bytes(), target.read_bytes())
            # Inherits the fixture's network namespace and credential-free environment.
            # Confirm import comes from the exact staged path, not the source tree.
            subprocess.run([sys.executable, "-c", "import sys; from pathlib import Path; sys.path.insert(0, sys.argv[1]); "
                            "import firebase_library_legacy_review as module; "
                            "assert Path(module.__file__).resolve() == Path(sys.argv[1]) / 'firebase_library_legacy_review.py'; "
                            "assert callable(module.make_manual_owner_repair)", directory], check=True)
