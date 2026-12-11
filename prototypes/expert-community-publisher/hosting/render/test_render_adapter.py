from io import BytesIO
import os
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch
from wsgiref.util import setup_testing_defaults
from render_wsgi import DISPATCH, create_render_wsgi


class TestRender(unittest.TestCase):
    def call(self, app, path, method, expected, **env):
        environ = {"PATH_INFO": path, "REQUEST_METHOD": method, "wsgi.input": BytesIO(), **env}
        setup_testing_defaults(environ)
        out = []
        result = app(environ, lambda status, headers: out.append(status))
        payload = b"".join(result)
        if hasattr(result, "close"):
            result.close()
        self.assertEqual(out, [expected])
        return payload

    def test_roles_and_readiness_are_inherited(self):
        def worker(env, start):
            self.assertEqual(env["pointify.host_role"], "backup")
            start("503 Service Unavailable", [])
            return [b"unconfigured"]

        app = create_render_wsgi(worker)
        self.assertEqual(self.call(app, "/healthz", "GET", "503 Service Unavailable"), b"unconfigured")
        self.call(app, DISPATCH, "POST", "503 Service Unavailable",
                  **{"pointify.host_role": "primary", "HTTP_X_POINTIFY_HOST_ROLE": "primary"})

    def test_unrelated_path_method_stay_out_of_worker(self):
        app = create_render_wsgi(lambda *_: self.fail("unexpected worker invocation"))
        self.call(app, "/v1/community/expert/catalog", "GET", "404 Not Found")
        self.call(app, DISPATCH, "GET", "405 Method Not Allowed")

    def test_only_one_render_and_health_stays_available(self):
        def worker(env, start):
            start("200 OK", [])
            yield b"first"
            yield b"last"

        app = create_render_wsgi(worker)
        env = {"PATH_INFO": DISPATCH, "REQUEST_METHOD": "POST"}
        setup_testing_defaults(env)
        never_iterated = app(env, lambda *_: None)
        never_iterated.close()
        active = app(env, lambda *_: None)
        self.assertEqual(next(active), b"first")
        self.call(app, DISPATCH, "POST", "503 Service Unavailable")
        self.call(app, "/healthz", "GET", "200 OK")
        active.close()
        self.call(app, DISPATCH, "POST", "200 OK")

    def test_startup_rejects_invalid_port(self):
        with patch.dict(os.environ, {"PORT": "10000"}):
            config = runpy.run_path(str(Path(__file__).with_name("render-gunicorn.conf.py")))
        self.assertEqual(config["bind"], "0.0.0.0:10000")
        self.assertEqual(config["workers"], 1)
        with patch.dict(os.environ, {"PORT": "18012"}), self.assertRaises(ValueError):
            runpy.run_path(str(Path(__file__).with_name("render-gunicorn.conf.py")))


if __name__ == "__main__":
    unittest.main()
