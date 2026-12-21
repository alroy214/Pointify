"""Hosted Android contract fixture. This process never connects to live Firebase."""
import argparse
from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import ssl
from wsgiref.simple_server import WSGIRequestHandler, make_server

from firestore_claim import EmulatorFirestore
from firestore_server import Timestamp, fields
from pointify_recipe_worker import make_wsgi
from pointify_sprite_renderer import PointifySpriteRenderer
from publication_gateway import make_publication_wsgi
from trusted_dispatch import DISPATCH, make_dispatch_wsgi

OWNER = "android-wire-owner"
STRANGER = "other-fixture-owner"
FIXTURE_DISPATCH = "android-isolated-fixture-dispatch-only"
FIXTURE_PREFIX = "/api/expert/v2/"


def timestamp(time):
    return Timestamp(time.isoformat().replace("+00:00", "Z"))


def seed_recipe(db, assets, now):
    vocab = json.loads((assets / "vocab.json").read_text())
    recipe = dict(version=2, model=1, tokenIds=[vocab["red"], vocab["dragon"]] + [0] * 10,
                  seed=42, format=1, motion=1, hotX=9, hotY=9)
    db.request("commit", {"writes": [
        {"update": {"name": db.path(path), "fields": fields(values)}} for path, values in (
            ("config/community", {"enabled": True, "writesEnabled": True, "publicReadEnabled": True}),
            ("config/expertRecipeQueue", {"enabled": True, "pilotUids": [OWNER, STRANGER]}),
            (f"expertRecipeRequests/{OWNER}/slots/1",
             {"recipe": recipe, "ownerUid": OWNER, "createdAt": timestamp(now - timedelta(seconds=5))}),
        )
    ]})


def verify_fixture_token(token):
    if token == "isolated-owner-fixture-token":
        return {"uid": OWNER, "email_verified": True}
    if token == "isolated-stranger-fixture-token":
        return {"uid": STRANGER, "email_verified": True}
    raise ValueError("not a local test identity")


class SilentRequestHandler(WSGIRequestHandler):
    def log_request(self, code="-", size="-"):
        pass


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--firestore-port", type=int, required=True)
    parser.add_argument("--assets", type=Path, required=True)
    parser.add_argument("--native", type=Path, required=True)
    parser.add_argument("--tls-cert", type=Path, required=True)
    parser.add_argument("--tls-key", type=Path, required=True)
    parser.add_argument("--https-port", type=int, default=443)
    args = parser.parse_args()
    db = EmulatorFirestore(args.firestore_port, "demo-pointify-android-wire")
    now = datetime.now(timezone.utc).replace(microsecond=0)
    seed_recipe(db, args.assets, now)
    engine = PointifySpriteRenderer(args.assets, args.native)
    worker = make_wsgi(db, engine, FIXTURE_DISPATCH, clock=lambda: now)
    dispatch = make_dispatch_wsgi(db, verify_fixture_token, worker, role="primary",
                                  dispatcher_key=FIXTURE_DISPATCH, clock=lambda: now)
    publish = make_publication_wsgi(db, verify_fixture_token, clock=lambda: now)

    def router(env, start):
        original = env["PATH_INFO"]
        if original == "/healthz" and env["REQUEST_METHOD"] == "GET":
            start("200 OK", [("Content-Type", "text/plain"), ("Content-Length", "5")])
            return [b"ready"]
        if not original.startswith(FIXTURE_PREFIX):
            start("404 Not Found", [("Content-Length", "0")])
            return [b""]
        rewritten = dict(env, PATH_INFO="/v2/community/expert/" + original[len(FIXTURE_PREFIX):])
        selected = dispatch if DISPATCH.fullmatch(rewritten["PATH_INFO"]) else publish
        return selected(rewritten, start)

    with make_server("127.0.0.1", args.https_port, router, handler_class=SilentRequestHandler) as server:
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.load_cert_chain(args.tls_cert, args.tls_key)
        server.socket = tls.wrap_socket(server.socket, server_side=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
