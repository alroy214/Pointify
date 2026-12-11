from datetime import datetime, timezone
from email.message import Message
from hashlib import sha256
from io import BytesIO
import json
import os
import unittest
from unittest.mock import Mock, patch

from bridge_receipt import MAX_TRUSTED_REQUEST, receipt_digest
from pointify_recipe_worker import WORKER_PATH, make_wsgi
from protected_primary import PrimaryUnavailable, ProtectedPrimary, preview_primary_bridge
from trusted_dispatch import make_dispatch_wsgi

ORIGIN = "https://operator-selected-preview.vercel.app"
KEY = "isolated-worker-test-key-" * 2
BYPASS = "isolated-automation-test-key-" * 2
RECEIPT = ("projects/demo/db/documents/expertRecipeRequests/owner/slots/1", "2026-12-11T00:00:00Z")
JOB = "4" * 64
NOW = datetime(2026, 12, 11, tzinfo=timezone.utc)
OWNER = sha256(b"owner").hexdigest()


class TransportTest(unittest.TestCase):
    def relay(self, status, payload, content_type="application/json"):
        conn = Mock()
        conn.getresponse.return_value.status = status
        conn.getresponse.return_value.headers = Message()
        conn.getresponse.return_value.headers["Content-Type"] = content_type
        conn.getresponse.return_value.read.return_value = payload
        factory = Mock(return_value=conn)
        return ProtectedPrimary(ORIGIN, BYPASS, KEY, connection=factory), factory, conn

    def test_pinned_and_typed_server_request(self):
        relay, factory, conn = self.relay(200, b'{"status":"ready_for_review"}')
        self.assertEqual(relay("a" * 128, 10, JOB, RECEIPT), ("200 OK", "ready_for_review"))
        factory.assert_called_once_with("operator-selected-preview.vercel.app", timeout=40)
        args, kwargs = conn.request.call_args
        self.assertEqual(args, ("POST", "/api/expert"))
        self.assertEqual(kwargs["headers"], {"Content-Type": "application/json", "Accept": "application/json",
                         "Authorization": f"Bearer {KEY}", "x-vercel-protection-bypass": BYPASS})
        self.assertLessEqual(len(kwargs["body"]), MAX_TRUSTED_REQUEST)
        self.assertEqual(json.loads(kwargs["body"]), {"uid": "a" * 128, "slot": 10,
                         "jobId": JOB, "receiptDigest": receipt_digest(RECEIPT)})
        conn.close.assert_called_once()

    def test_refuses_modified_origins_and_never_follows_redirects(self):
        for origin in ("http://preview.vercel.app", "https://evil.example",
                       "https://preview.vercel.app/x", "https://preview.vercel.app@evil.example",
                       "https://preview.vercel.app:444", ORIGIN + "?secret=x"):
            with self.subTest(origin=origin), self.assertRaises(ValueError):
                ProtectedPrimary(origin, BYPASS, KEY)
        relay, factory, conn = self.relay(302, b"redirect")
        with self.assertRaises(PrimaryUnavailable):
            relay("owner", 1, JOB, RECEIPT)
        conn.request.assert_called_once()
        factory.assert_called_once()
        conn.close.assert_called_once()

    def test_rejects_large_duplicate_or_unexpected_responses(self):
        for status, body, mime in (
            (200, b"a" * 1025, "application/json"),
            (200, b'{"status":"ready_for_review","status":"ready_for_review"}', "application/json"),
            (200, b'{"status":"ready_for_review"}', "text/html"),
            (200, b'{"status":"rendering"}', "application/json"),
        ):
            relay, _, conn = self.relay(status, body, mime)
            with self.subTest(body=body[:30]), self.assertRaises(PrimaryUnavailable):
                relay("owner", 1, JOB, RECEIPT)
            conn.close.assert_called_once()

    def test_environment_default_off(self):
        with patch.dict(os.environ, {}, clear=True):
            self.assertIsNone(preview_primary_bridge())
        with patch.dict(os.environ, {"POINTIFY_VERCEL_BRIDGE_ENABLED": "1"}, clear=True):
            with self.assertRaises(ValueError):
                preview_primary_bridge()


class DurableTest(unittest.TestCase):
    def setUp(self):
        self.backup = Mock(side_effect=self.worker_reply)
        self.primary = Mock(return_value=("200 OK", "ready_for_review"))
        self.state = None
        self.app = make_dispatch_wsgi(None,
            lambda token: {"uid":"owner", "email_verified":token == "ok"}, self.backup,
            role="backup", dispatcher_key=KEY, primary_bridge=self.primary, clock=lambda: NOW)

    def worker_reply(self, env, start):
        self.assertEqual(env["pointify.host_role"], "backup")
        self.assertEqual(env["pointify.expected_receipt"], RECEIPT)
        start("200 OK", [])
        return [b'{"status":"ready_for_review"}']

    def read(self, db, paths):
        if len(paths) == 2:
            return [{"enabled":True,"writesEnabled":True},
                    {"enabled":True,"pilotUids":["owner"]}]
        self.assertEqual(paths, (f"expertV2TrustedJobs/{OWNER}-{JOB}",))
        return [self.state]

    def call(self, auth="ok"):
        captured = []
        env = {"PATH_INFO":"/v2/community/expert/slots/1/dispatch",
               "REQUEST_METHOD":"POST", "HTTP_AUTHORIZATION":"Bearer "+auth}
        with patch("trusted_dispatch._read", side_effect=self.read), patch(
                "trusted_dispatch.read_owned_recipe_slot", return_value=(JOB,None,RECEIPT)):
            body = b"".join(self.app(env, lambda status, headers: captured.append(status)))
        return captured[0], json.loads(body)

    def test_primary_first_from_verified_owner(self):
        self.assertEqual(self.call()[1], {"jobId": JOB, "status":"ready_for_review"})
        self.primary.assert_called_once_with("owner", 1, JOB, RECEIPT)
        self.backup.assert_not_called()
        self.assertEqual(self.call("unverified")[0], "403 Forbidden")
        self.primary.assert_called_once()

    def test_ambiguous_timeout_cannot_authorize_backup(self):
        self.primary.side_effect = PrimaryUnavailable
        self.assertEqual(self.call()[0], "503 Service Unavailable")
        self.backup.assert_not_called()

    def test_sticky_backup_only_after_durable_queue(self):
        def queue(*_):
            self.state = {"owner":OWNER,"status":"queued","route":"backup_queued"}
            return "202 Accepted", "backup_queued"
        self.primary.side_effect = queue
        self.assertEqual(self.call()[0], "200 OK")
        self.assertEqual(self.call()[0], "200 OK")
        self.primary.assert_called_once()

    def test_timeout_with_active_lease_returns_rendering(self):
        def active(*_):
            self.state = {"owner":OWNER,"status":"claimed","provider":"primary",
                          "generation":1,"route":"new","expiresAt":int(NOW.timestamp())+60}
            raise PrimaryUnavailable()
        self.primary.side_effect = active
        self.assertEqual(self.call()[1], {"jobId":JOB, "status":"rendering"})
        self.backup.assert_not_called()
        self.state["expiresAt"] = int(NOW.timestamp())
        self.assertEqual(self.call()[1], {"jobId":JOB, "status":"ready_for_review"})
        self.backup.assert_called_once()
        self.primary.assert_called_once()


class WorkerBindingTest(unittest.TestCase):
    def call(self, role, job, digest):
        db = Mock()
        app = make_wsgi(db, Mock(), KEY, approved=lambda *_: True, clock=lambda: NOW)
        body = json.dumps({"uid":"owner","slot":1,"jobId":job,"receiptDigest":digest}).encode()
        env = {"PATH_INFO":WORKER_PATH,"REQUEST_METHOD":"POST","CONTENT_TYPE":"application/json",
               "CONTENT_LENGTH":str(len(body)),"HTTP_AUTHORIZATION":"Bearer "+KEY,
               "pointify.host_role":role,"wsgi.input":BytesIO(body)}
        capture = []
        with patch("pointify_recipe_worker.read_owned_recipe_slot", return_value=(JOB,{},RECEIPT)), patch(
                "pointify_recipe_worker.claim_owned_recipe_slot", side_effect=LookupError) as claim:
            b"".join(app(env, lambda status, headers: capture.append(status)))
        if claim.called:
            self.assertEqual(claim.call_args.kwargs["expected_receipt"], RECEIPT)
        return capture[0], claim.called

    def test_wrong_binding_or_role_refused_before_claim(self):
        digest = receipt_digest(RECEIPT)
        self.assertEqual(self.call("primary", JOB, digest), ("400 Bad Request", True))
        self.assertEqual(self.call("primary", "1"*64, digest), ("400 Bad Request", False))
        self.assertEqual(self.call("primary", JOB, "1"*64), ("400 Bad Request", False))
        self.assertEqual(self.call("backup", JOB, digest), ("400 Bad Request", False))


if __name__ == "__main__":
    unittest.main()
