"""Synthetic test for unmounted report HTTP adapter; no live traffic."""
import io
import json
import unittest
from unittest.mock import patch
from report_submission_mount import FLAG, PATH, PROJECT, make_report_adapter

ENV = {FLAG: "1", "POINTIFY_V2_PUBLICATION_API": "1", "GOOGLE_CLOUD_PROJECT": PROJECT}
DEPENDENCIES = dict.fromkeys(("db", "key", "scope", "verify_claims", "acquire_token",
                             "post_issue", "read_issue", "reconcile_issue", "clock"), object())
DEPENDENCIES["verify_claims"] = lambda token: {"iss": "https://securetoken.google.com/" + PROJECT,
    "aud": PROJECT, "email_verified": True, "sub": "fixture_user"}
BODY = b'{"designId":"fixture_design","reason":"spam","action":"submit"}'


class TestReportMount(unittest.TestCase):
    def make(self, env=None, **kw):
        config = dict(activation_attested=True, legacy_ingest_active=False,
                      dependency_factory=lambda: DEPENDENCIES, admission=lambda: True,
                      bounded_body_reader=lambda env, size, deadline: env["wsgi.input"].read(size))
        config.update(kw)
        return make_report_adapter(ENV if env is None else env, **config)

    def call(self, route, raw=BODY, **kw):
        env = {"PATH_INFO": PATH, "REQUEST_METHOD": "POST", "QUERY_STRING": "",
               "CONTENT_LENGTH": str(len(raw)), "CONTENT_TYPE": "application/json",
               "HTTP_AUTHORIZATION": "Bearer fixture.fake.token", "wsgi.input": io.BytesIO(raw)}
        env.update(kw)
        op = []
        result = b"".join(route(env, lambda *args: op.extend(args)))
        self.assertEqual(dict(op[1])["Content-Length"], str(len(result)))
        self.assertEqual(dict(op[1])["Cache-Control"], "no-store")
        return op[0], json.loads(result), env["wsgi.input"].tell()

    def test_default_off_and_all_fences(self):
        fail = lambda: self.fail("dependencies must not load")
        for env, kw in [
            ({}, {}), ({**ENV, FLAG: "0"}, {}), ({**ENV, "POINTIFY_V2_PUBLICATION_API": "0"}, {}),
            ({**ENV, "GOOGLE_CLOUD_PROJECT": "wrong"}, {}),
            ({**ENV, "FIRESTORE_EMULATOR_HOST": "fixture"}, {}),
            ({**ENV, "FIREBASE_AUTH_EMULATOR_HOST": "fixture"}, {}),
            (ENV, {"activation_attested": False}), (ENV, {"legacy_ingest_active": True}),
            (ENV, {"admission": None}), (ENV, {"bounded_body_reader": None}),
        ]:
            self.assertIsNone(self.make(env, dependency_factory=fail, **kw))

    def test_factory_exact(self):
        with self.assertRaises(ValueError):
            self.make(dependency_factory=lambda: {"unknown": object()})

    @patch("report_submission_mount.submit_report")
    def test_statuses_generic_and_no_private_fields(self, submit):
        for internal, status, external in [
            ("completed", "200 OK", "completed"), ("saved_pending", "202 Accepted", "saved_pending"),
            ("waiting", "409 Conflict", "waiting"), ("existing_untracked", "409 Conflict", "existing"),
            ("rate_limited", "429 Too Many Requests", "retry"), ("rejected", "403 Forbidden", "rejected"),
            ("missing", "404 Not Found", "missing"), ("unexpected", "503 Service Unavailable", "waiting"),
        ]:
            submit.return_value = internal
            self.assertEqual(self.call(self.make())[:2], (status, {"status": external}))
        self.assertEqual(submit.call_args.args, ("Bearer fixture.fake.token", "fixture_design", "spam", "submit"))
        args = submit.call_args.kwargs
        cached = args.pop("verify_claims")
        self.assertEqual(args, {k: v for k, v in {**DEPENDENCIES, "raw_body_size": len(BODY)}.items()
                                if k != "verify_claims"})
        self.assertEqual(cached("fixture.fake.token"), DEPENDENCIES["verify_claims"]("fixture.fake.token"))
        with self.assertRaises(ValueError):
            cached("different")

    @patch("report_submission_mount.submit_report")
    def test_invalid_ingress_never_enters_submission(self, submit):
        for raw, kw in [
            (BODY, {"REQUEST_METHOD": "GET"}), (BODY, {"QUERY_STRING": "scope=override"}),
            (BODY, {"CONTENT_TYPE": "text/plain"}), (BODY, {"HTTP_AUTHORIZATION": "bad"}),
            (BODY, {"HTTP_TRANSFER_ENCODING": "chunked"}), (BODY, {"TRANSFER_ENCODING": "chunked"}),
            (BODY, {"HTTP_CONTENT_LENGTH": str(len(BODY))}), (BODY, {"CONTENT_LENGTH": "63,63"}),
            (BODY, {"HTTP_CONTENT_TYPE": "application/json"}), (BODY, {"HTTP_CONTENT_ENCODING": "gzip"}),
            (BODY, {"CONTENT_LENGTH": "01"}), (BODY, {"CONTENT_LENGTH": "999"}),
            (BODY, {"CONTENT_LENGTH": str(len(BODY)+1)}), (b"x"*513, {}),
            (b'{"designId":"x","designId":"y","reason":"spam","action":"submit"}', {}),
            (b'{"designId":"x","reason":"spam","action":"submit","scope":"x"}', {}),
            (b'{"designId":"x","reason":"spam","action":"other"}', {}),
            (b'["x"]', {}), (b'{"designId":"x","reason":1,"action":"submit"}', {}),
        ]:
            self.assertIn(self.call(self.make(), raw, **kw)[0], ("400 Bad Request", "405 Method Not Allowed"))
        submit.assert_not_called()

    @patch("report_submission_mount.submit_report")
    def test_external_ingress_before_malformed_body(self, submit):
        for gate, status in [(lambda: False, "429 Too Many Requests"),
                             (lambda: (_ for _ in ()).throw(OSError()), "503 Service Unavailable")]:
            self.assertEqual(self.call(self.make(admission=gate), b"broken"), (status,
                {"status": "retry" if status.startswith("429") else "waiting"}, 0))
        submit.assert_not_called()

    @patch("report_submission_mount.submit_report")
    def test_auth_before_body_and_single_verification(self, submit):
        calls = []
        def bad_token(token):
            calls.append(token)
            return {}
        def forbidden_read(*args):
            self.fail("unauthenticated body must never be read")
        route = self.make(dependency_factory=lambda: {**DEPENDENCIES, "verify_claims": bad_token},
                          bounded_body_reader=forbidden_read)
        self.assertEqual(self.call(route), ("403 Forbidden", {"status": "rejected"}, 0))
        self.assertEqual(calls, ["fixture.fake.token"])
        submit.assert_not_called()

    @patch("report_submission_mount.submit_report")
    @patch("report_submission_mount.monotonic", side_effect=[10.0, 14.0])
    def test_body_deadline_rejects_late_result(self, clock, submit):
        def reader(env, size, deadline):
            self.assertEqual(deadline, 13.0)
            return env["wsgi.input"].read(size)
        self.assertEqual(self.call(self.make(bounded_body_reader=reader))[0], "400 Bad Request")
        submit.assert_not_called()

    @patch("report_submission_mount.submit_report", side_effect=OSError())
    def test_uncertain_not_success(self, submit):
        self.assertEqual(self.call(self.make())[:2], ("409 Conflict", {"status": "waiting"}))


if __name__ == "__main__":
    unittest.main()
