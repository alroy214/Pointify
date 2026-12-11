from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import json
import unittest
from unittest.mock import patch

from trusted_dispatch import WORKER_PATH, make_dispatch_wsgi

NOW = datetime(2026, 12, 11, tzinfo=timezone.utc)
RECEIPT = ("projects/demo/db/documents/expertRecipeRequests/owner/slots/1", "2026-12-11T00:00:00Z")
JOB = "4" * 64
OWNER = sha256(b"owner").hexdigest()
KEY = "example-test-only-" * 3


class DispatchTests(unittest.TestCase):
    def setUp(self):
        self.calls = []
        self.paused = False
        self.state = None
        self.slot = patch("trusted_dispatch.read_owned_recipe_slot", return_value=(JOB, None, RECEIPT))
        self.slot.start()
        self.addCleanup(self.slot.stop)
        self.data = patch("trusted_dispatch._read", side_effect=self.read)
        self.data.start()
        self.addCleanup(self.data.stop)

    def read(self, db, paths):
        if len(paths) == 2:
            return [{"enabled": True, "writesEnabled": True},
                    {"enabled": True, "pilotUids": ["owner"], "primaryDispatchPaused": self.paused}]
        self.assertEqual(paths, (f"expertV2TrustedJobs/{OWNER}-{JOB}",))
        return [self.state]

    def worker(self, env, start):
        self.assertEqual(env["PATH_INFO"], WORKER_PATH)
        self.assertEqual(env["HTTP_AUTHORIZATION"], f"Bearer {KEY}")
        self.assertEqual(env["pointify.expected_receipt"], RECEIPT)
        self.assertEqual(json.load(env["wsgi.input"]), {"uid": "owner", "slot": 1})
        self.assertNotIn("HTTP_X_POINTIFY_HOST_ROLE", env)
        self.calls.append(env["pointify.host_role"])
        start("200 OK", [])
        return [b'{"status":"ready_for_review","sha256":"private"}']

    def call(self, role, **extra):
        auth = lambda token: {"uid": "owner", "email_verified": token == "ok"}
        app = make_dispatch_wsgi(None, auth, self.worker, role=role,
                                 dispatcher_key=KEY, clock=lambda: NOW)
        status = []
        result = app({"PATH_INFO": "/v2/community/expert/slots/1/dispatch", "REQUEST_METHOD": "POST",
                      "HTTP_AUTHORIZATION": "Bearer ok", "CONTENT_LENGTH": "0", **extra},
                     lambda code, headers: status.append(code))
        payload = json.loads(b"".join(result))
        return status[0].split()[0], payload

    def test_primary_dispatch_uses_same_owner_receipt_and_ignores_header(self):
        self.assertEqual(self.call("primary", HTTP_X_POINTIFY_HOST_ROLE="backup"),
                         ("200", {"jobId": JOB, "status": "ready_for_review"}))
        self.assertEqual(self.calls, ["primary"])

    def test_backup_does_not_admit_new_unless_trusted_primary_pause(self):
        self.assertEqual(self.call("backup"), ("202", {"jobId": JOB, "status": "wait_for_primary"}))
        self.assertEqual(self.calls, [])
        self.paused = True
        self.assertEqual(self.call("primary")[0], "503")
        self.assertEqual(self.call("backup")[0], "200")
        self.assertEqual(self.calls, ["backup"])

    def test_persisted_queue_is_sticky_and_backup_works_without_primary(self):
        self.state = {"owner": OWNER, "status": "queued", "route": "backup_queued"}
        self.assertEqual(self.call("primary"), ("202", {"jobId": JOB, "status": "backup_queued"}))
        self.assertEqual(self.call("backup")[0], "200")
        self.assertEqual(self.calls, ["backup"])

    def test_timeout_cannot_escape_live_lease_and_expiry_can(self):
        self.state = {"owner": OWNER, "status": "claimed", "route": "new", "provider": "primary",
                      "generation": 1, "expiresAt": int(NOW.timestamp())+1}
        self.assertEqual(self.call("backup")[1]["status"], "rendering")
        self.assertFalse(self.calls)
        self.state["expiresAt"] -= 1
        self.assertEqual(self.call("backup")[0], "200")
        self.assertEqual(self.calls, ["backup"])

    def test_ready_request_does_not_consume_render_and_invalid_inputs_never_dispatch(self):
        self.state = {"owner": OWNER, "status": "ready"}
        self.assertEqual(self.call("backup"), ("202", {"jobId": JOB, "status": "ready_for_review"}))
        self.assertEqual(self.call("primary", CONTENT_LENGTH="9")[0], "400")
        self.assertEqual(self.call("primary", QUERY_STRING="host=other")[0], "400")
        self.assertEqual(self.call("primary", HTTP_AUTHORIZATION="Bearer unverified")[0], "403")
        self.assertEqual(self.calls, [])

    def test_expired_backup_does_not_return_to_primary_or_consume_again(self):
        self.state = {"owner": OWNER, "status": "claimed", "route": "backup_queued", "provider": "backup",
                      "generation": 2, "expiresAt": int(NOW.timestamp())}
        self.assertEqual(self.call("primary")[1]["status"], "expired")
        self.assertEqual(self.call("backup")[1]["status"], "expired")
        self.assertEqual(self.calls, [])


if __name__ == "__main__":
    unittest.main()
