from http.client import HTTPConnection
from io import BytesIO
import os
import sys
from threading import Thread
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from wsgiref.simple_server import make_server

from preview_mount import BASE, ISSUER, MAX_CONFIRM, PROJECT, project_token, trusted_worker_bearer
from render_wsgi import create_render_wsgi


class IngressTest(unittest.TestCase):
    def setUp(self):
        self.calls = []
        self.active = patch.dict(os.environ, {
            "POINTIFY_V2_PUBLICATION_API": "1", "GOOGLE_CLOUD_PROJECT": PROJECT,
            "POINTIFY_WORKER_ENABLED": "1", "POINTIFY_DISPATCHER_KEY": "safe-fake-key-only-" * 2,
            "FIRESTORE_EMULATOR_HOST": "", "FIREBASE_AUTH_EMULATOR_HOST": "",
        }, clear=False)
        self.active.start()
        self.addCleanup(self.active.stop)

    def client(self, env, start):
        self.calls.append((env["PATH_INFO"], env["REQUEST_METHOD"], env["HTTP_AUTHORIZATION"],
                           env["wsgi.input"].read()))
        status = "200 OK" if env["HTTP_AUTHORIZATION"] == "Bearer fake-user" else "403 Forbidden"
        body = b"{}"
        start(status, [("Content-Type", "application/json"), ("Content-Length", "2")])
        return [body]

    def request(self, server, path, method="POST", headers=None, payload=b""):
        with server:
            thread = Thread(target=server.serve_forever, daemon=True)
            thread.start()
            conn = HTTPConnection(*server.server_address, timeout=4)
            try:
                conn.putrequest(method, path)
                for h, value in (headers or {}).items():
                    conn.putheader(h, value)
                conn.endheaders(payload)
                res = conn.getresponse()
                buf = res.read()
                return res.status, buf
            finally:
                conn.close()
                server.shutdown()
                thread.join(4)

    def render(self, path, method="POST", **headers):
        app = create_render_wsgi(lambda *_: self.fail("unexpected worker access"), self.client,
                                 check_worker_bearer=trusted_worker_bearer)
        return self.request(make_server("127.0.0.1", 0, app), path, method,
                           {"Authorization": "Bearer fake-user", **headers})

    def test_dispatch_is_reachable_on_the_android_style_render_origin_without_content_length(self):
        path = "/api/expert/v2/slots/1/dispatch"
        self.assertEqual(self.render(path), (200, b"{}"))
        self.assertEqual(self.calls, [(BASE + "slots/1/dispatch", "POST", "Bearer fake-user", b"")])

    def test_limits_methods_and_untrusted_raw_routes_stop_before_services(self):
        path = "/api/expert/v2/slots/1/dispatch"
        for origin in (self.render,):
            self.assertEqual(origin(path, "GET")[0], 405)
            self.assertEqual(origin(path, "PUT")[0], 405)
            self.assertEqual(origin(path, **{"Content-Length": "1"})[0], 400)
            self.assertEqual(origin(path, **{"Transfer-Encoding": "chunked"})[0], 400)
            self.assertEqual(origin("/api/expert/v2/jobs/" + "a" * 64 + "/publish",
                                    **{"Content-Length": str(MAX_CONFIRM + 1),
                                       "Content-Type": "application/json"})[0], 400)
        # Raw Render routes use the external worker bearer, never an Android bearer.
        self.assertEqual(self.render(BASE + "worker")[0], 403)
        self.assertEqual(self.calls, [])

    def test_render_staged_readiness_unchanged(self):
        from render_wsgi import DISPATCH
        def staged(env, start):
            status = "200 OK" if env["PATH_INFO"] == "/healthz" else "503 Service Unavailable"
            start(status, [("Content-Length", "2")])
            return [b"{}"]
        app = create_render_wsgi(staged)
        for method, path, expected in (("GET", "/healthz", 200), ("POST", DISPATCH, 503),
                                        ("POST", "/api/expert/v2/slots/1/dispatch", 404)):
            self.assertEqual(self.request(make_server("127.0.0.1", 0, app), path, method)[0], expected)
        self.assertEqual(self.calls, [])

    def test_google_verifier_uses_preview_audience_and_exact_issuer(self):
        def check(token, request, *, audience):
            self.assertEqual(audience, PROJECT)
            return {"iss": ISSUER if token == "correct" else "https://securetoken.google.com/other",
                    "aud": PROJECT, "sub": "owner", "email_verified": True}
        with patch.dict(sys.modules, {
            "google.auth.transport.requests": SimpleNamespace(Request=lambda: None),
            "google.oauth2.id_token": SimpleNamespace(verify_firebase_token=check),
        }):
            self.assertEqual(project_token("correct"), {"uid": "owner", "email_verified": True})
            with self.assertRaises(ValueError):
                project_token("other")


if __name__ == "__main__":
    unittest.main()
