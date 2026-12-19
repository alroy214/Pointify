"""Download-only guest transport on the existing Render Preview hostname."""
from base64 import b64decode
from datetime import datetime, timezone
import json
import re

from firebase_gallery_catalog import ID, Unavailable
from firebase_gallery_projection import plan
from firebase_gallery_sources import PREFIX, package_selected_profile, read_verified_sources
from firebase_gallery_vector import vector_svg

GALLERY_PATH = re.compile(
    r"/api/expert/v2/gallery(?:-catalog|/([a-f0-9]{64})/(preview|download[.]pointify))"
)


def select(db, target, mode):
    if db.prefix != PREFIX or (target is not None and not ID.fullmatch(target)):
        raise Unavailable()

    def read(tx):
        core, config, expert = db.read(tx, ("config", "community"),
                                      ("config", "communityGallery"), ("config", "expertRecipeQueue"),
                                      mask=["enabled", "publicReadEnabled"])
        if (any(row is None or row.fields.get("enabled") is not True for row in (core, config, expert))
                or core.fields.get("publicReadEnabled") is not True):
            raise Unavailable()
        vector, experts, vector_complete, expert_complete = read_verified_sources(db, tx)
        cutoff = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
        index, metadata, bindings = plan(vector, experts, cutoff=cutoff,
                                         vector_complete=vector_complete, expert_complete=expert_complete)
        selected = index["ids"][:3]
        if target is None:
            items = []
            for ident in selected:
                package_selected_profile(db, tx, bindings[ident])
                item = metadata[ident]
                items.append({"id": ident, "type": item["kind"], "publishedAt": item["publishedAt"]})
            return ("application/json", json.dumps({"items": items}).encode(), None), []
        if target not in selected:
            raise Unavailable()
        package = package_selected_profile(db, tx, bindings[target])
        if mode == "download.pointify":
            return ("application/json", package, "attachment; filename=cursor.pointify"), []
        if mode != "preview":
            raise Unavailable()
        if metadata[target]["kind"] == "vector":
            return ("image/svg+xml", vector_svg(package), None), []
        return ("image/png", b64decode(json.loads(package)["image"], validate=True), None), []

    return db.transact(read, read_only=True)


def make_gallery_wsgi(db):
    def app(env, start):
        route = GALLERY_PATH.fullmatch(env.get("PATH_INFO", ""))
        bad_framing = (env.get("QUERY_STRING") or env.get("HTTP_AUTHORIZATION")
                       or env.get("HTTP_TRANSFER_ENCODING") or env.get("HTTP_CONTENT_ENCODING")
                       or env.get("CONTENT_LENGTH") not in (None, "", "0"))
        status, content, payload, disposition = "404 Not Found", "application/json", b'{"status":"not_found"}', None
        if route is not None and not bad_framing and env.get("REQUEST_METHOD") == "GET":
            try:
                content, payload, disposition = select(db, *route.groups())
                status = "200 OK"
            except Unavailable:
                pass
            except Exception:
                status, payload = "503 Service Unavailable", b'{"status":"unavailable"}'
        headers = [("Content-Type", content), ("Content-Length", str(len(payload))),
                   ("Cache-Control", "no-store, private, max-age=0"),
                   ("X-Content-Type-Options", "nosniff"),
                   ("Content-Security-Policy", "default-src 'none'; sandbox")]
        if disposition:
            headers.append(("Content-Disposition", disposition))
        start(status, headers)
        return [payload]

    return app
