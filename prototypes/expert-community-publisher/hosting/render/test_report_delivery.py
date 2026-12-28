import io
import json
import unittest
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from threading import Lock

from report_delivery import (ReportCoordinator, ReportRejected, issue_body, make_report_wsgi,
                             _confirmed, _ref_marker, PATH, REPO)
from firestore_server import Document


class FakeDB:
    def __init__(self):
        self.rows = {}
        self.lock = Lock()
        self.counter = 0

    def seed(self, path, fields):
        self.counter += 1
        self.rows[path] = Document(str(self.counter), dict(fields))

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
        self.seed(self.target)
        self.coordinator = ReportCoordinator(self.db, self.gh, clock=lambda: self.now)

    def seed(self, marker, status="published", image=False):
        owner, slot = marker.rsplit("_", 1)
        self.db.seed(("designs", marker), {"ownerUid": owner, "slot": slot, "status": status,
                                          "hasImage": image, "version": 1})

    def submit(self, who="reporter-secret", marker=None, reason="spam"):
        return self.coordinator.submit(who, marker or self.target, reason)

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
        self.assertEqual(3, len(self.db.rows))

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
            return {"sub": "reporter-secret", "email_verified": True}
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
