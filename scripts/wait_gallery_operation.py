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



def wait_then_authorize(operation, read, authorize, **wait_options):
    """Receipt readiness is a wake, never a grant to generate files."""
    if not wait_for_ready(operation, read, **wait_options):
        return False
    from firebase_gallery_catalog import Unavailable
    try:
        return authorize(operation) is True
    except Unavailable:
        return False


def _read_only_firestore(token):
    from firestore_server import Firestore, FirestoreError

    class PreviewOperationReader(Firestore):
        def request(self, method, suffix, body=None):
            if (method != "POST" or suffix not in (":beginTransaction", ":batchGet", ":rollback")
                    or type(body) is not dict
                    or (suffix == ":beginTransaction" and body != {"options": {"readOnly": {}}})
                    or (suffix != ":beginTransaction" and not body.get("transaction"))):
                raise ValueError("Preview operation transport is read only.")
            request = Request(self.url + suffix, data=json.dumps(body).encode(), method="POST",
                              headers={"Authorization": "Bearer " + token, "Content-Type": "application/json",
                                       "Accept": "application/json", "Cache-Control": "no-cache"})
            try:
                with build_opener(NoRedirect()).open(request, timeout=8) as response:
                    raw = response.read(131_073)
                    if len(raw) > 131_072 or response.headers.get_content_type() != "application/json":
                        raise ValueError("Invalid Preview authorization response.")
                    return json.loads(raw)
            except HTTPError:
                raise FirestoreError("PREVIEW_READ_REJECTED") from None

    if type(token) is not str or not re.fullmatch(r"[A-Za-z0-9._~-]{20,4096}", token):
        raise ValueError("Invalid exact Preview authorization.")
    return PreviewOperationReader("pointify-community-preview", oauth_token=lambda: token)


def main(argv, env):
    if (env.get("GOOGLE_CLOUD_PROJECT") != "pointify-community-preview"
            or env.get("POINTIFY_GALLERY_OPERATION_WAIT_ENABLED") != "1"
            or env.get("FIRESTORE_EMULATOR_HOST") or len(argv) != 2):
        raise SystemExit("Exact Preview operation wait unavailable.")
    token = env.get("FIREBASE_PREVIEW_READ_ACCESS_TOKEN", "")
    from authorize_gallery_operation import authorize_current_ready_operation
    from firestore_server import FirestoreError
    try:
        db = _read_only_firestore(token)
        ready = wait_then_authorize(
            argv[1], lambda operation, timeout: read_operation(operation, token, timeout),
            lambda operation: authorize_current_ready_operation(db, opaque_operation=operation),
        )
    except (ValueError, OSError, TypeError, KeyError, FirestoreError):
        raise SystemExit("Exact Preview operation wait unavailable.") from None
    # Review-only result; never exports an authorization to write/publish.
    print("authoritative-ready" if ready else "deferred")


if __name__ == "__main__":
    import os
    import sys
    main(sys.argv, os.environ)
