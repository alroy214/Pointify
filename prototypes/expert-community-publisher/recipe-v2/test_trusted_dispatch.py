from datetime import datetime, timezone
from hashlib import sha256
from io import BytesIO
import json
import unittest
from unittest.mock import Mock, patch

from firestore_claim import claim_render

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

    def call(self, role, *, bridge=None, suffix="dispatch", **extra):
        auth = lambda token: {"uid": "owner", "email_verified": token == "ok"}
        app = make_dispatch_wsgi(None, auth, self.worker, role=role,
                                 dispatcher_key=KEY, clock=lambda: NOW, primary_bridge=bridge)
        status = []
        result = app({"PATH_INFO": f"/v2/community/expert/slots/1/{suffix}", "REQUEST_METHOD": "POST",
                      "HTTP_AUTHORIZATION": "Bearer ok", "CONTENT_LENGTH": "0", **extra},
                     lambda code, headers: status.append(code))
        payload = json.loads(b"".join(result))
        return status[0].split()[0], payload

    def test_primary_dispatch_uses_same_owner_receipt_and_ignores_header(self):
        self.assertEqual(self.call("primary", HTTP_X_POINTIFY_HOST_ROLE="backup"),
                         ("200", {"jobId": JOB, "status": "ready_for_review"}))
        self.assertEqual(self.calls, ["primary"])

    def test_versioned_route_requires_matching_job_without_legacy_fallback(self):
        suffix = "dispatch-exact-v1"
        self.assertEqual(self.call("primary", suffix=suffix)[0], "400")
        self.assertEqual(self.call("primary", suffix=suffix, HTTP_X_POINTIFY_EXPECTED_JOB=JOB + "," + JOB)[0],
                         "400")
        self.assertEqual(self.call("primary", suffix=suffix, HTTP_X_POINTIFY_EXPECTED_JOB="5" * 64)[0], "412")
        self.assertFalse(self.calls)
        self.assertEqual(self.call("primary", suffix=suffix, HTTP_X_POINTIFY_EXPECTED_JOB=JOB)[0], "200")
        self.assertEqual(self.calls, ["primary"])

    def test_matching_expected_job_dispatches_once_and_duplicate_ready_is_read_only(self):
        self.assertEqual(self.call("primary", HTTP_X_POINTIFY_EXPECTED_JOB=JOB)[0], "200")
        self.state = {"owner": OWNER, "status": "ready"}
        self.assertEqual(self.call("primary", HTTP_X_POINTIFY_EXPECTED_JOB=JOB),
                         ("202", {"jobId": JOB, "status": "ready_for_review"}))
        self.assertEqual(self.calls, ["primary"])

    def test_stale_job_does_not_read_job_state_invoke_bridge_or_call_worker(self):
        self.data.stop()
        with patch("trusted_dispatch._read", return_value=[
                {"enabled": True, "writesEnabled": True},
                {"enabled": True, "pilotUids": ["owner"]}]) as read:
            bridge = Mock()
            self.assertEqual(self.call("backup", bridge=bridge, HTTP_X_POINTIFY_EXPECTED_JOB="5" * 64),
                             ("412", {"status": "stale_receipt"}))
            bridge.assert_not_called()
            read.assert_called_once()
        self.assertEqual(self.calls, [])

    def test_malformed_and_repeated_expected_job_headers_fail_closed(self):
        bridge = Mock()
        for invalid in ("", JOB.upper().replace("4", "A"), JOB + ", " + JOB, JOB + "," + JOB, JOB + " "):
            with self.subTest(invalid=invalid):
                self.assertEqual(self.call("backup", bridge=bridge, HTTP_X_POINTIFY_EXPECTED_JOB=invalid),
                                 ("400", {"status": "invalid_request"}))
        bridge.assert_not_called()
        self.assertEqual(self.calls, [])

    def test_replacement_after_ingress_rolls_back_without_claim_write(self):
        db = Mock()
        db.path.side_effect = lambda value: value
        db.request.side_effect = [
            {"transaction": "mock"},
            [{"found": {"name": RECEIPT[0], "updateTime": "replaced"}}],
            {},
        ]
        recipe = dict(version=2, model=1, tokenIds=[3, 10946] + [0] * 10,
                      seed=17, format=1, motion=1, hotX=0, hotY=17)
        with self.assertRaisesRegex(ValueError, "recipe slot changed before admission"):
            claim_render(db, uid="owner", job_id=JOB, raw_recipe=recipe, now=NOW,
                         verified_email=True, primary_available=True, backup_ready=False, receipt=RECEIPT)
        self.assertEqual([call.args[0] for call in db.request.call_args_list],
                         ["beginTransaction", "batchGet", "rollback"])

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
