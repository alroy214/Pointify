"""Unmounted protected Pointify library manifest response adapter.

The trusted host must supply authorization and the complete read callback.
This module owns neither identity rules nor network/Firestore permissions.
"""
from enum import Enum
import json

from firebase_gallery_catalog import Unavailable
from firebase_library_exact_top import LibraryCoverageUnavailable, MAX_FILE_BYTES
from stage_public_cursor_library import ASSET, DIGEST, MAX_MANIFEST_BYTES, StagedCursorLibrary


class LibraryFailure(str, Enum):
    ORIGINAL_UNAVAILABLE = "original-unavailable"
    CATALOG_UNAVAILABLE = "catalog-unavailable"


def _manifest(staged):
    if type(staged) is not StagedCursorLibrary or type(staged.manifest) is not bytes:
        raise Unavailable()
    payload = staged.manifest
    if not 1 <= len(payload) <= MAX_MANIFEST_BYTES:
        raise Unavailable()
    data = json.loads(payload)
    if (type(data) is not dict or data.keys() != {"schema", "revision", "assets"}
            or type(data["schema"]) is not int or data["schema"] != 1
            or type(data["revision"]) is not str or DIGEST.fullmatch(data["revision"]) is None
            or type(data["assets"]) is not list
            or json.dumps(data, separators=(",", ":"), sort_keys=True).encode("ascii") != payload):
        raise Unavailable()
    previous = ""
    pairs = {}
    for item in data["assets"]:
        if type(item) is not dict or item.keys() != {"file", "bytes", "sha256"}:
            raise Unavailable()
        name, size, digest = (item[key] for key in ("file", "bytes", "sha256"))
        if (type(name) is not str or ASSET.fullmatch(name) is None or name <= previous
                or type(size) is not int or not 1 <= size <= MAX_FILE_BYTES
                or type(digest) is not str or DIGEST.fullmatch(digest) is None):
            raise Unavailable()
        stem, suffix = name.split(".")
        pairs.setdefault(stem, set()).add(suffix)
        previous = name
    if any(parts != {"png", "pointify"} for parts in pairs.values()):
        raise Unavailable()
    return payload


def _respond(start_response, status, body):
    start_response(status, [
        ("Content-Type", "application/json"), ("Content-Length", str(len(body))),
        ("Cache-Control", "no-store"), ("X-Content-Type-Options", "nosniff"),
    ])
    return [body]


def _unavailable(start_response, error):
    body = json.dumps({"error": error.value}, separators=(",", ":")).encode("ascii")
    return _respond(start_response, "503 Service Unavailable", body)


def make_library_manifest_wsgi(*, path, authorize, read_complete_stage):
    """Provide only a metadata response for one exact, bodyless endpoint.

    The future host chooses a protected path and binds its verified job check.
    No auth is inferred from the incoming request, and the reader receives no
    caller-supplied collection, selectors, pagination or filters.
    """
    if type(path) is not str or not path.startswith("/") or not callable(authorize) or not callable(read_complete_stage):
        raise ValueError("protected service bindings required")

    def app(environ, start_response):
        if environ.get("PATH_INFO") != path:
            return _respond(start_response, "404 Not Found", b'{"error":"not-found"}')
        if (environ.get("REQUEST_METHOD") != "GET" or environ.get("QUERY_STRING", "") != ""
                or environ.get("CONTENT_LENGTH", "") not in ("", "0")
                or environ.get("HTTP_TRANSFER_ENCODING")):
            return _respond(start_response, "400 Bad Request", b'{"error":"invalid-request"}')
        try:
            allowed = authorize(environ) is True
        except Exception:
            allowed = False
        if not allowed:
            return _respond(start_response, "403 Forbidden", b'{"error":"forbidden"}')
        try:
            body = _manifest(read_complete_stage())
        except LibraryCoverageUnavailable as error:
            reason = (LibraryFailure.ORIGINAL_UNAVAILABLE
                      if error.args == ("regular-canonical-proof-unavailable",)
                      else LibraryFailure.CATALOG_UNAVAILABLE)
            return _unavailable(start_response, reason)
        except Exception:
            return _unavailable(start_response, LibraryFailure.CATALOG_UNAVAILABLE)
        return _respond(start_response, "200 OK", body)

    return app
