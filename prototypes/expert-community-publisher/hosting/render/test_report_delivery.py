import io
import json
import unittest
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from threading import Lock
from time import time
from unittest.mock import patch, mock_open

from report_delivery import (GitHubReports, ReportCoordinator, ReportRejected, issue_body, make_report_wsgi,
                             _confirmed, _ref_marker, PATH, REPO, verify_public_regular)
from firestore_server import Document, Timestamp, native_erasure_operation_path


class FakeDB:
    def __init__(self):
        self.rows = {}
        self.lock = Lock()
        self.counter = 0

    def seed(self, path, fields):
        self.counter += 1
        version = (datetime(2026, 12, 28, tzinfo=timezone.utc) + timedelta(microseconds=self.counter)).isoformat().replace("+00:00", "Z")
        self.rows[path] = Document(version, dict(fields))

    def read(self, tx, *paths, require_complete=False):
        assert require_complete
        return [self.rows.get(path) for path in paths]

    def write(self, path, fields, exists=None, version=None):
        return {"path": path, "fields": fields, "exists": exists, "version": version}

    def transact(self, callback):
        with self.lock:
            result, writes = callback("tx")
            for w in writes:
                old = self.rows.get(w["path"])
                assert w["exists"] is not False or old is None
                assert w["version"] is None or old.version == w["version"]
            for w in writes:
                fields = dict(w["fields"])
                if "updateTransforms" in w:
                    assert w["updateTransforms"] == [{"fieldPath": "createdAt", "setToServerValue": "REQUEST_TIME"}]
                    fields["createdAt"] = "server-timestamp"
                self.seed(w["path"], fields)
            return result


class FakeGitHub:
    def __init__(self):
        self.creates = []
        self.lookups = []
        self.outcome = "success"
        self.issues = {}
        self.tokens = 0

    def token(self):
        self.tokens += 1
        if self.outcome == "token_failure":
            raise IOError()
        return "fake-token"

    def create(self, token, ref, reason, permalink=None):
        assert token == "fake-token"
        self.creates.append(issue_body(ref, reason, permalink))
        if self.outcome == "unknown_before":
            raise TimeoutError()
        self.issues[ref] = len(self.creates)
        if self.outcome == "ambiguous":
            raise TimeoutError()
        return self.issues[ref]

    def reconcile(self, token, ref):
        self.lookups.append(ref)
        return self.issues.get(ref)


class ReportDeliveryTest(unittest.TestCase):
    def setUp(self):
        self.db = FakeDB()
        self.gh = FakeGitHub()
        self.now = datetime(2026, 12, 28, tzinfo=timezone.utc)
        self.target = "creator_1"
        self.db.seed(("config", "community"), {"enabled": True, "publicReadEnabled": True, "writesEnabled": True})
        self.account("reporter-secret")
        self.account("reporter")
        self.seed(self.target)
        self.checked = []
        def public_verifier(db, tx, marker, row):
            self.checked.append((tx, marker, row.version))
        self.coordinator = ReportCoordinator(self.db, self.gh, clock=lambda: self.now, public_verifier=public_verifier)

    def account(self, uid, birth=1_700_000_000_000):
        self.db.seed(("communityAccountErasureAccountGenerations", uid), {"createdAtMs": birth})

    def seed(self, marker, status="published", image=False):
        owner, slot = marker.rsplit("_", 1)
        self.account(owner)
        self.db.seed(("designs", marker), {"ownerUid": owner, "slot": slot, "status": status,
                                          "hasImage": image, "version": 1,
                                          "createdAt": Timestamp("2025-01-01T00:00:00Z"),
                                          "publishedAt": Timestamp("2025-01-01T00:00:01Z")})

    def submit(self, who="reporter-secret", marker=None, reason="spam"):
        return self.coordinator.submit(who, int(self.now.timestamp()), marker or self.target, reason)

    def advance(self):
        self.now += timedelta(seconds=61)

    def test_auth_owner_unknown_and_non_regular_fail_before_writes(self):
        self.seed("creator_2", status="hidden")
        self.seed("creator_3", image=True)
        for actor, marker, reason in (("creator", self.target, "spam"), ("", self.target, "spam"),
                                      ("reporter", "missing_1", "spam"), ("reporter", "creator_2", "spam"),
                                      ("reporter", "creator_3", "spam"), ("reporter", self.target, "other-text")):
            with self.subTest(actor=actor, marker=marker), self.assertRaises(ReportRejected):
                self.submit(actor, marker, reason)
        self.assertEqual([], self.gh.creates)
        self.assertFalse(any("reports" in path or path[0] == "pointifyReportDelivery" for path in self.db.rows))

    def test_public_config_and_actor_owner_erasure_fail_closed(self):
        def rejected():
            with self.assertRaises(ReportRejected):
                self.submit()
            self.assertFalse(self.gh.creates)
            self.assertNotIn(("designs", self.target, "reports", "reporter-secret"), self.db.rows)
        config = ("config", "community")
        initial = dict(self.db.rows[config].fields)
        for key in initial:
            self.db.seed(config, dict(initial, **{key: False}))
            rejected()
        self.db.seed(config, initial)
        for uid in ("reporter-secret", "creator"):
            parent, key = native_erasure_operation_path(uid)
            for path in ((parent, key), (parent, key.upper()), ("communityAccountErasureOwnerFences", key),
                         ("communityAccountErasureOwnerFences", key.upper()),
                         ("communityVectorAccountVisibility", uid), ("communityVectorOwnerVisibility", uid)):
                self.db.seed(path, {"state": "hidden"})
                rejected()
                del self.db.rows[path]
        self.account("reporter-secret", int(self.now.timestamp()) * 1000 + 1)
        rejected()
        self.account("reporter-secret")
        self.account("creator", int(self.now.timestamp()) * 1000)
        rejected()
        self.account("creator")
        previous = self.db.rows[("designs", self.target)].fields
        self.db.seed(("designs", self.target), dict(previous, version=True))
        rejected()
        self.db.seed(("designs", self.target), previous)
        self.coordinator.public_verifier = lambda *args: (_ for _ in ()).throw(ReportRejected())
        rejected()

    def test_exact_public_proof_native_binding_and_legacy_mismatch(self):
        source = self.db.rows[("designs", self.target)]
        from hashlib import sha256
        stable = sha256(("pointify-regular-private-slot-v1\n" + self.target).encode("ascii")).hexdigest()
        self.db.seed(("regularGalleryStableSlots", stable), {"schema": 1})
        with patch("regular_firestore_contract.read_current_regular_catalog_assets", return_value={"visibility": "retired"}) as native:
            with self.assertRaises(ReportRejected):
                verify_public_regular(self.db, "tx", self.target, source)
            native.assert_called_once()
        with patch("regular_firestore_contract.read_current_regular_catalog_assets", return_value={"visibility": "current"}):
            verify_public_regular(self.db, "tx", self.target, source)
        del self.db.rows[("regularGalleryStableSlots", stable)]
        with patch("firebase_library_legacy_witness.read_legacy_public_regular_witness", return_value=None) as legacy:
            with self.assertRaises(ReportRejected):
                verify_public_regular(self.db, "tx", self.target, source)
            legacy.assert_called_once()

    def test_success_preserves_canonical_report_and_no_private_fields(self):
        self.assertEqual("delivered", self.submit())
        report = self.db.rows[("designs", self.target, "reports", "reporter-secret")].fields
        self.assertEqual({"actorUid": "reporter-secret", "reason": "spam", "details": "", "createdAt": "server-timestamp"}, report)
        self.assertEqual("delivered", self.submit())
        self.assertEqual(1, len(self.gh.creates))
        self.assertNotIn("reporter-secret", self.gh.creates[0])
        self.assertNotIn(self.target, self.gh.creates[0])
        self.assertNotIn("Marker:", self.gh.creates[0])
        with self.assertRaises(ReportRejected):
            self.submit(reason="abuse")

    def test_prepared_report_cannot_claim_changed_source_revision(self):
        actor, auth = "reporter-secret", int(self.now.timestamp())
        record = self.coordinator.prepare(actor, auth, self.target, "spam")
        path = ("designs", self.target)
        original = self.db.rows[path].fields
        self.db.seed(path, dict(original, publishedAt=Timestamp("2025-01-01T00:00:02Z")))
        with self.assertRaises(ReportRejected):
            self.coordinator.transition(actor, self.target, record["ref"], "ready", "sending", claim=True, auth_time=auth)
        self.assertFalse(self.gh.creates)
        self.assertEqual("ready", self.db.rows[self.coordinator._outbox(self.target, actor)].fields["state"])

    def test_delivered_does_not_reuse_actor_or_owner_generation(self):
        self.assertEqual("delivered", self.submit())
        report = self.db.rows[("designs", self.target, "reports", "reporter-secret")]
        for uid in ("reporter-secret", "creator"):
            self.account(uid, 1_701_000_000_000)
            with self.assertRaises(ReportRejected):
                self.submit()
            self.account(uid)
        self.assertEqual(1, len(self.gh.creates))
        self.assertIs(report, self.db.rows[("designs", self.target, "reports", "reporter-secret")])

    def test_post_token_authority_change_prevents_create_and_reconcile(self):
        old_token = self.gh.token
        def changed():
            self.account("reporter-secret", 1_701_000_000_000)
            return old_token()
        self.gh.token = changed
        self.assertEqual("pending", self.submit())
        self.assertFalse(self.gh.creates)
        self.assertFalse(self.gh.lookups)
        self.advance()
        with self.assertRaises(ReportRejected):
            self.submit()
        self.assertFalse(self.gh.creates)
        self.assertFalse(self.gh.lookups)

    def test_legacy_outbox_and_report_without_incarnation_fail_closed(self):
        actor = "reporter-secret"
        self.db.seed(("designs", self.target, "reports", actor), {"actorUid": actor, "reason": "spam", "details": "", "createdAt": "legacy"})
        with self.assertRaises(ReportRejected):
            self.submit()
        box = self.coordinator._outbox(self.target, actor)
        self.db.seed(box, {"ref": "a" * 32, "reason": "spam", "markerId": self.target, "state": "sending", "nextCheckAt": 0})
        with self.assertRaises(ReportRejected):
            self.submit()
        self.assertFalse(self.gh.creates)
        self.assertFalse(self.gh.lookups)

    def test_duplicate_concurrent_posts_produce_at_most_one_issue(self):
        with ThreadPoolExecutor(max_workers=4) as pool:
            results = list(pool.map(lambda _: self.submit(), range(12)))
        self.assertIn("delivered", results)
        self.assertEqual(1, len(self.gh.creates))

    def test_ambiguous_post_reconciles_after_explicit_retry_no_duplicate(self):
        self.gh.outcome = "ambiguous"
        self.assertEqual("pending", self.submit())
        self.assertEqual("pending", self.submit())
        self.assertEqual([], self.gh.lookups)
        self.advance()
        self.assertEqual("delivered", self.submit())
        self.assertEqual(1, len(self.gh.creates))
        self.assertEqual(1, len(self.gh.lookups))

    def test_unknown_never_reissues_even_when_lookup_missing(self):
        self.gh.outcome = "unknown_before"
        self.assertEqual("pending", self.submit())
        self.advance()
        self.assertEqual("pending", self.submit())
        self.advance()
        self.assertEqual("pending", self.submit())
        self.assertEqual(1, len(self.gh.creates))

    def test_prepost_token_failure_may_retry_once_cooldown_passes(self):
        self.gh.outcome = "token_failure"
        self.assertEqual("pending", self.submit())
        self.gh.outcome = "success"
        self.assertEqual("pending", self.submit())
        self.assertEqual(1, self.gh.tokens)
        self.advance()
        self.assertEqual("delivered", self.submit())
        self.assertEqual(1, len(self.gh.creates))

    def test_rate_quota_per_reporter_and_day(self):
        for i in range(1, 7):
            self.seed("creator_" + str(i))
        for i in range(1, 6):
            self.assertEqual("delivered", self.submit(marker="creator_" + str(i)))
        with self.assertRaises(ReportRejected):
            self.submit(marker="creator_6")
        self.assertEqual("delivered", self.submit(marker="creator_1"))
        self.assertEqual(5, len(self.gh.creates))
        self.now += timedelta(days=1)
        self.assertEqual("delivered", self.submit(marker="creator_6"))

    def test_unsafe_mapping_never_copied_and_no_invented_link(self):
        self.coordinator.resolve_permalink = lambda _: "https://example.org/private?uid=reporter-secret"
        self.assertEqual("delivered", self.submit())
        self.assertNotIn("example.org", self.gh.creates[0])
        self.assertNotIn("reporter-secret", self.gh.creates[0])

    def test_app_token_grant_exact_private_repo_and_no_broad_permissions(self):
        transport = GitHubReports(now=lambda: 1000)
        safe = {"permissions": {"issues": "write", "metadata": "read"},
                "repositories": [{"full_name": REPO, "private": True}], "token": "ghs_" + "x" * 40}
        for accepted in (safe, dict(safe, permissions={"issues": "write"})):
            with patch("builtins.open", mock_open(read_data=b"x" * 512)), patch("jwt.encode", return_value="synthetic-assertion"), patch.object(transport, "_request", return_value=accepted):
                self.assertEqual(safe["token"], transport.token())
        for bad in (dict(safe, permissions={"issues": "write", "contents": "write"}),
                    dict(safe, repositories=[{"full_name": REPO, "private": False}]),
                    dict(safe, repositories=[{"full_name": "alroy214/Pointify", "private": True}])):
            with patch("builtins.open", mock_open(read_data=b"x" * 512)), patch("jwt.encode", return_value="synthetic-assertion"), patch.object(transport, "_request", return_value=bad), self.assertRaises(ReportRejected):
                transport.token()

    def test_issue_confirmation_exact_private_repo_path_and_assignee(self):
        ref = "a" * 32
        record = {"number": 5, "html_url": "https://github.com/" + REPO + "/issues/5",
                  "body": _ref_marker(ref), "assignees": [{"login": "alroy214"}]}
        self.assertEqual(5, _confirmed(record, ref))
        self.assertIsNone(_confirmed(dict(record, html_url="https://github.com/alroy214/Pointify/issues/5"), ref))
        self.assertIsNone(_confirmed(dict(record, assignees=[]), ref))
        self.assertIsNone(_confirmed(dict(record, body="not the marker"), ref))

    def test_wsgi_requires_authority_and_minimal_payload(self):
        def verify(token):
            if token != "valid-test-token-proof":
                raise ValueError()
            return {"sub": "reporter-secret", "email_verified": True, "auth_time": int(time())}
        app = make_report_wsgi(self.coordinator, verify)

        def call(payload, token="valid-test-token-proof"):
            data = json.dumps(payload).encode()
            result = []
            env = {"PATH_INFO": PATH, "REQUEST_METHOD": "POST", "CONTENT_TYPE": "application/json",
                   "CONTENT_LENGTH": str(len(data)), "HTTP_AUTHORIZATION": "Bearer " + token,
                   "wsgi.input": io.BytesIO(data)}
            wire = b"".join(app(env, lambda code, headers: result.append(code)))
            return result[0], json.loads(wire)
        body = {"markerId": self.target, "reason": "spam"}
        self.assertEqual("401 Unauthorized", call(body, "bad-test-token-proof")[0])
        self.assertEqual("400 Bad Request", call(dict(body, actorUid="other"))[0])
        self.assertEqual(("200 OK", {"status": "delivered"}), call(body))
        self.assertEqual(1, len(self.gh.creates))


if __name__ == "__main__":
    unittest.main()
