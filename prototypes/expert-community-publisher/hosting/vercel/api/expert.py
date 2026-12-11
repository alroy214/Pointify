"""Preview-only Vercel adapter for the private Expert worker."""
from http.server import BaseHTTPRequestHandler
from io import BytesIO
import os
import re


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
        self.wfile.write(body)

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
        if self.path.startswith("/api/expert/v2/"):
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
        if self.path.startswith("/api/expert/v2/"):
            return self.publication_route("POST")
        if not self.available():
            return
        lengths = self.headers.get_all("Content-Length", [])
        mime_types = self.headers.get_all("Content-Type", [])
        auth = self.headers.get_all("Authorization", [])
        if (len(lengths) != 1 or not re.fullmatch(r"[0-9]{1,3}", lengths[0])
                or not 1 <= int(lengths[0]) <= 256 or mime_types != ["application/json"]
                or self.headers.get("Transfer-Encoding") or self.headers.get("Content-Encoding")):
            return self.reply(400, b'{"status":"invalid_request"}')
        if len(auth) != 1 or not re.fullmatch(r"Bearer [A-Za-z0-9._-]{32,256}", auth[0]):
            return self.reply(403, b'{"status":"forbidden"}')
        try:
            body = self.rfile.read(int(lengths[0]))
            if len(body) != int(lengths[0]):
                return self.reply(400, b'{"status":"invalid_request"}')
            self.forward("POST", "/v2/community/expert/worker", body, auth[0])
        except Exception:
            self.reply(503, b'{"status":"unavailable"}')

    def publication_route(self, method):
        if (
            os.getenv("VERCEL_ENV") != "preview"
            or os.getenv("POINTIFY_V2_PUBLICATION_API") != "1"
            or os.getenv("FIRESTORE_EMULATOR_HOST")
            or os.getenv("FIREBASE_AUTH_EMULATOR_HOST")
        ):
            return self.reply(404, b'{"status":"not_found"}')
        token = self.headers.get_all("x-vercel-oidc-token", [])
        if len(token) != 1:
            return self.reply(503, b'{"status":"unavailable"}')
        length = self.headers.get_all("Content-Length", [])
        payload = b""
        if method == "POST":
            if (len(length) != 1 or not re.fullmatch("[0-9]{1,3}", length[0])
                    or not 1 <= int(length[0]) <= 192
                    or self.headers.get_all("Content-Type", []) != ["application/json"]
                    or self.headers.get("Transfer-Encoding") or self.headers.get("Content-Encoding")):
                return self.reply(400, b'{"status":"invalid_request"}')
            payload = self.rfile.read(int(length[0]))
            if len(payload) != int(length[0]):
                return self.reply(400, b'{"status":"invalid_request"}')
        try:
            from google.auth.transport.requests import Request
            from google.oauth2.id_token import verify_firebase_token
            from pointify_recipe_worker import PREVIEW_PROJECT, PreviewFirestore
            from preview_identity import token_supplier
            from publication_gateway import BASE, make_publication_wsgi

            def firebase(bearer):
                claims = verify_firebase_token(bearer, Request(), audience=PREVIEW_PROJECT)
                if claims.get("iss") != f"https://securetoken.google.com/{PREVIEW_PROJECT}":
                    raise ValueError("unexpected identity issuer")
                return {"uid": claims.get("sub"), "email_verified": claims.get("email_verified")}

            statuses = []
            def start(status, headers):
                mime = dict(headers)["Content-Type"]
                statuses.append((int(status.split(" ", 1)[0]), mime))
            auth = self.headers.get_all("Authorization", [])
            env = {"REQUEST_METHOD": method, "PATH_INFO": BASE + self.path[len("/api/expert/v2/"):],
                   "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(payload)),
                   "HTTP_AUTHORIZATION": auth[0] if len(auth) == 1 else "",
                   "wsgi.input": BytesIO(payload)}
            service = make_publication_wsgi(PreviewFirestore(token_supplier(token[0])), firebase)
            body = b"".join(service(env, start))
            if len(statuses) != 1 or len(body) > 360_000:
                raise ValueError("invalid worker response")
            code, mime = statuses[0]
        except Exception:
            return self.reply(503, b'{"status":"unavailable"}')
        self.reply(code, body, mime)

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
