"""Preview-only Vercel adapter for the private Expert worker."""
from http.server import BaseHTTPRequestHandler
from io import BytesIO
import os
import re

from bridge_receipt import MAX_TRUSTED_REQUEST

from preview_mount import (MAX_REPLY, client_env, client_path, enabled, make_client_wsgi,
                           request_shape, trusted_worker_bearer)


class handler(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def reply(self, code, body, mime='application/json'):
        self.send_response(code)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def is_client_route(self):
        return (self.path.startswith("/api/expert/v2/")
                or self.path.startswith("/api/expert?pointify_route="))

    def available(self):
        if self.path != "/api/expert":
            self.reply(404, b'{"status":"not_found"}')
            return False
        if (os.getenv("VERCEL_ENV") != "preview" or os.getenv("POINTIFY_WORKER_ENABLED") != "1"
                or os.getenv("GOOGLE_CLOUD_PROJECT") != "pointify-community-preview"
                or os.getenv("FIRESTORE_EMULATOR_HOST") or os.getenv("FIREBASE_AUTH_EMULATOR_HOST")):
            self.reply(503, b'{"status":"unavailable"}')
            return False
        return True

    def do_GET(self):
        if self.is_client_route():
            return self.publication_route("GET")
        if self.path == "/api/expert/connection":
            return self.identity_probe()
        if self.available():
            try:
                self.forward("GET", "/healthz", b"", "")
            except Exception:
                self.reply(503, b'{"status":"unavailable"}')

    def identity_probe(self):
        if (os.getenv("VERCEL_ENV") != "preview" or
                os.getenv("POINTIFY_PREVIEW_OIDC_PROBE") != "1" or
                os.getenv("FIRESTORE_EMULATOR_HOST") or os.getenv("FIREBASE_AUTH_EMULATOR_HOST")):
            return self.reply(404, b'{"status":"not_found"}')
        from preview_identity import verified_firestore_read
        token = self.headers.get_all("x-vercel-oidc-token", [])
        if len(token) != 1:
            return self.reply(503, b'{"firebase":"runtime_identity_missing"}')
        try:
            if verified_firestore_read(token[0]):
                return self.reply(200, b'{"firebase":"preview_read_verified"}')
        except Exception:
            return self.reply(503, b'{"firebase":"preview_identity_or_read_failed"}')
        return self.reply(503, b'{"firebase":"preview_config_not_found"}')

    def do_POST(self):
        if self.is_client_route():
            return self.publication_route("POST")
        if not self.available():
            return
        lengths = self.headers.get_all("Content-Length", [])
        mime_types = self.headers.get_all("Content-Type", [])
        auth = self.headers.get_all("Authorization", [])
        if (len(lengths) != 1 or not re.fullmatch(r"[0-9]{1,3}", lengths[0])
                or not 1 <= int(lengths[0]) <= MAX_TRUSTED_REQUEST or mime_types != ["application/json"]
                or self.headers.get("Transfer-Encoding") or self.headers.get("Content-Encoding")):
            return self.reply(400, b'{"status":"invalid_request"}')
        if len(auth) != 1 or not trusted_worker_bearer(auth[0]):
            return self.reply(403, b'{"status":"forbidden"}')
        try:
            body = self.rfile.read(int(lengths[0]))
            if len(body) != int(lengths[0]):
                return self.reply(400, b'{"status":"invalid_request"}')
            self.forward("POST", "/v2/community/expert/worker", body, auth[0])
        except Exception:
            self.reply(503, b'{"status":"unavailable"}')

    def publication_route(self, method):
        if os.getenv("VERCEL_ENV") != "preview" or not enabled():
            return self.reply(404, b'{"status":"not_found"}')
        try:
            path = client_path(self.path, allow_rewrite=True)
        except ValueError:
            return self.reply(400, b'{"status":"invalid_request"}')
        kind, error, size = request_shape(
            path, method, self.headers.get_all("Content-Length", []),
            self.headers.get_all("Content-Type", []), transfer=self.headers.get("Transfer-Encoding"),
            encoding=self.headers.get("Content-Encoding"))
        if error:
            return self.reply(error, b'{"status":"invalid_request"}')
        token = self.headers.get_all("x-vercel-oidc-token", [])
        if len(token) != 1:
            return self.reply(503, b'{"status":"unavailable"}')
        try:
            from preview_identity import token_supplier

            payload = self.rfile.read(size) if size else b""
            if len(payload) != size:
                return self.reply(400, b'{"status":"invalid_request"}')
            auth = self.headers.get_all("Authorization", [])
            env = client_env(method, path, payload, auth[0] if len(auth) == 1 else "")
            if kind == "dispatch":
                expected = self.headers.get_all("X-Pointify-Expected-Job", [])
                if expected:
                    # A combined/repeated field is rejected by the strict dispatcher grammar.
                    env["HTTP_X_POINTIFY_EXPECTED_JOB"] = ",".join(expected)
            service = make_client_wsgi(token_supplier(token[0]), "primary")
            statuses = []
            def start(status, headers):
                statuses.append((int(status.split(" ", 1)[0]), dict(headers)["Content-Type"]))
            wire = bytearray()
            result = service(env, start)
            try:
                for part in result:
                    if type(part) is not bytes or len(wire) + len(part) > MAX_REPLY:
                        raise ValueError("invalid response")
                    wire.extend(part)
            finally:
                if hasattr(result, "close"):
                    result.close()
            if len(statuses) != 1:
                raise ValueError("invalid status")
            code, mime = statuses[0]
        except Exception:
            return self.reply(503, b'{"status":"unavailable"}')
        self.reply(code, wire, mime)

    def do_PATCH(self):
        if self.is_client_route():
            return self.publication_route("PATCH")
        return self.reply(404, b'{"status":"not_found"}')

    do_DELETE = do_PATCH
    do_PUT = do_PATCH
    do_HEAD = do_PATCH
    do_OPTIONS = do_PATCH

    def forward(self, method, path, body, auth):
        from pointify_recipe_worker import create_wsgi
        statuses = []
        def start(status, _):
            statuses.append(int(status.split(" ", 1)[0]))
        env = {"REQUEST_METHOD": method, "PATH_INFO": path, "CONTENT_TYPE": "application/json",
               "CONTENT_LENGTH": str(len(body)), "HTTP_AUTHORIZATION": auth, "wsgi.input": BytesIO(body),
               "pointify.host_role": "primary"}
        from preview_identity import token_supplier
        identity = self.headers.get_all("x-vercel-oidc-token", [])
        if len(identity) != 1:
            raise ValueError("Preview runtime identity unavailable")
        result = create_wsgi(token_supplier(identity[0]))(env, start)
        wire = bytearray()
        try:
            for chunk in result:
                if not isinstance(chunk, bytes) or len(wire) + len(chunk) > 4096:
                    raise ValueError("invalid worker response")
                wire.extend(chunk)
        finally:
            if hasattr(result, "close"):
                result.close()
        if len(statuses) != 1:
            raise ValueError("invalid worker status")
        self.reply(statuses[0], wire)
