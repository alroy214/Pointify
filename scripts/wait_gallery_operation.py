"""Bounded exact Preview operation wait. No Firestore writes or output of receipts."""
import json
import re
import time
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, Request, build_opener

PREFIX = ("https://firestore.googleapis.com/v1/projects/pointify-community-preview/"
          "databases/(default)/documents/communityGalleryOperations/")
NAME = ("projects/pointify-community-preview/databases/(default)/documents/communityGalleryOperations/")
OPAQUE = re.compile(r"[a-f0-9]{64}")
REVISION = re.compile(r"[1-9][0-9]{0,15}")
FIELDS = {"schema", "operationId", "action", "generation", "state", "readyRevision"}


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def _typed(fields, name, kind):
    item = fields[name]
    if type(item) is not dict or item.keys() != {kind}:
        raise ValueError("Invalid exact Preview operation.")
    return item[kind]


def disposition(record, operation):
    if type(record) is not dict or record.get("name") != NAME + operation:
        raise ValueError("Invalid exact Preview operation.")
    fields = record.get("fields")
    if type(fields) is not dict or fields.keys() != FIELDS:
        raise ValueError("Invalid exact Preview operation.")
    if (_typed(fields, "schema", "integerValue") != "1"
            or _typed(fields, "operationId", "stringValue") != operation
            or _typed(fields, "action", "stringValue") not in ("publish", "hide", "delete", "restore")):
        raise ValueError("Invalid exact Preview operation.")
    generation = _typed(fields, "generation", "stringValue")
    if type(generation) is not str or not OPAQUE.fullmatch(generation):
        raise ValueError("Invalid exact Preview operation.")
    state = _typed(fields, "state", "stringValue")
    if state == "ready":
        revision = _typed(fields, "readyRevision", "stringValue")
        if type(revision) is not str or not REVISION.fullmatch(revision):
            raise ValueError("Invalid exact Preview operation.")
        return state, generation
    if state not in ("requested", "superseded", "aborted") or _typed(fields, "readyRevision", "nullValue") is not None:
        raise ValueError("Invalid exact Preview operation.")
    return state, generation


def read_operation(operation, token, timeout):
    if not OPAQUE.fullmatch(operation) or not re.fullmatch(r"[A-Za-z0-9._~-]{20,4096}", token):
        raise ValueError("Invalid exact Preview authorization.")
    req = Request(PREFIX + operation, headers={"Authorization": "Bearer " + token, "Accept": "application/json",
                                               "Cache-Control": "no-cache"})
    try:
        with build_opener(NoRedirect()).open(req, timeout=timeout) as response:
            raw = response.read(8193)
            if len(raw) > 8192 or response.headers.get_content_type() != "application/json":
                raise ValueError("Invalid exact Preview operation.")
            return json.loads(raw)
    except HTTPError as error:
        if error.code == 404:
            return None
        raise ValueError("Exact Preview operation unavailable.") from None


def wait_for_ready(operation, read, *, seconds=40, clock=time.monotonic, sleep=time.sleep):
    """Wait only within one run; True still requires a fresh canonical check."""
    if type(operation) is not str or not OPAQUE.fullmatch(operation) or type(seconds) is not int or not 1 <= seconds <= 40:
        raise ValueError("Invalid exact Preview wait scope.")
    generation = None
    deadline = clock() + seconds
    while (remaining := deadline - clock()) > 0:
        row = read(operation, min(remaining, 5))
        if clock() >= deadline or row is None:
            return False
        state, observed = disposition(row, operation)
        if generation is not None and generation != observed:
            return False
        generation = observed
        if state == "ready":
            return True
        if state != "requested":
            return False
        sleep(min(2, max(0, deadline - clock())))
    return False



if __name__ == "__main__":
    import os
    import sys
    token = os.getenv("FIREBASE_PREVIEW_READ_ACCESS_TOKEN", "")
    if os.getenv("GOOGLE_CLOUD_PROJECT") != "pointify-community-preview" or len(sys.argv) != 2:
        raise SystemExit("Exact Preview operation wait unavailable.")
    try:
        ready = wait_for_ready(sys.argv[1], lambda operation, timeout: read_operation(operation, token, timeout))
    except (ValueError, OSError, TypeError, KeyError):
        raise SystemExit("Exact Preview operation wait unavailable.") from None
    print("ready" if ready else "deferred")
