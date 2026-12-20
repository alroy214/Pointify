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


def _review_gallery_query(body):
    if set(body) != {"transaction", "structuredQuery"}:
        return False
    q = body["structuredQuery"]
    if type(q) is not dict:
        return False
    source = q.get("from")
    where = q.get("where")
    selected = q.get("select")
    if (type(source) is not list or len(source) != 1 or type(source[0]) is not dict
            or source[0].keys() != {"collectionId"} or type(where) is not dict
            or where.keys() != {"fieldFilter"} or type(selected) is not dict
            or selected.keys() != {"fields"}):
        return False
    fields = selected["fields"]
    if type(fields) is not list or not all(type(row) is dict and row.keys() == {"fieldPath"} for row in fields):
        return False
    collection = source[0]["collectionId"]
    keys = {row["fieldPath"] for row in fields}
    expected = {
        "designs": {"status", "ownerUid", "publishedAt", "hasImage", "version", "pointer"},
        "expertV2PublicMedia": {"status", "ownerKey", "publishedAt", "mime", "hotspotX", "hotspotY",
                                "publicationVisibility"},
        "expertV2TrustedJobs": {"status", "owner", "publicationId"},
    }
    if collection not in expected or keys != expected[collection] or len(fields) != len(keys):
        return False
    eq = where["fieldFilter"]
    if collection == "expertV2TrustedJobs":
        return (set(q) == {"from", "select", "where", "limit"} and type(q["limit"]) is int and q["limit"] == 2
                and type(eq) is dict and set(eq) == {"field", "op", "value"}
                and eq["field"] == {"fieldPath": "publicationId"} and eq["op"] == "EQUAL"
                and type(eq["value"]) is dict and set(eq["value"]) == {"stringValue"}
                and type(eq["value"]["stringValue"]) is str and OPAQUE.fullmatch(eq["value"]["stringValue"]) is not None)
    order = [dict(field={"fieldPath": key}, direction="DESCENDING")
             for key in (("__name__",) if collection == "expertV2PublicMedia" else ("publishedAt", "__name__"))]
    return (set(q) == {"from", "select", "where", "limit", "orderBy"} and type(q["limit"]) is int and q["limit"] == 49
            and q["orderBy"] == order
            and eq == {"field": {"fieldPath": "status"}, "op": "EQUAL", "value": {"stringValue": "published"}})


def _read_only_firestore(token, *, prepare=False, library_review=False):
    from firestore_server import Firestore, FirestoreError

    if library_review is True:
        from firebase_library_source_snapshot import allows_library_query

        def library_query(body):
            if allows_library_query(body):
                return True
            query = body.get("structuredQuery")
            return (type(query) is dict and query.get("from") == [{"collectionId": "expertV2TrustedJobs"}]
                    and _review_gallery_query(body))

    class PreviewOperationReader(Firestore):
        def request(self, method, suffix, body=None):
            allowed = (":beginTransaction", ":batchGet", ":rollback", ":runQuery") if prepare or library_review is True else (
                ":beginTransaction", ":batchGet", ":rollback"
            )
            if (method != "POST" or suffix not in allowed
                    or type(body) is not dict
                    or (suffix == ":beginTransaction" and body != {"options": {"readOnly": {}}})
                    or (suffix != ":beginTransaction" and not body.get("transaction"))):
                raise ValueError("Preview operation transport is read only.")
            if suffix == ":runQuery" and not (library_query(body) if library_review is True
                                               else _review_gallery_query(body)):
                raise ValueError("Query is outside the existing public gallery preparation.")
            request = Request(self.url + suffix, data=json.dumps(body).encode(), method="POST",
                              headers={"Authorization": "Bearer " + token, "Content-Type": "application/json",
                                       "Accept": "application/json", "Cache-Control": "no-cache"})
            try:
                with build_opener(NoRedirect()).open(request, timeout=8) as response:
                    maximum = 1_048_576 if prepare or library_review is True else 131_072
                    raw = response.read(maximum + 1)
                    if len(raw) > maximum or response.headers.get_content_type() != "application/json":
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
    from firebase_gallery_catalog import Unavailable
    from firestore_server import FirestoreError
    try:
        prepare = env.get("POINTIFY_GALLERY_OPERATION_PREPARE_ENABLED") == "1"
        db = _read_only_firestore(token, prepare=prepare)
        ready = wait_then_authorize(
            argv[1], lambda operation, timeout: read_operation(operation, token, timeout),
            lambda operation: authorize_current_ready_operation(db, opaque_operation=operation),
        )
        if ready and prepare:
            from datetime import datetime, timezone
            from pathlib import Path
            from prepare_current_operation_gallery import prepare_current_operation_gallery
            # Only the repository's checked-out README. Never write or export the returned bundle.
            readme = (Path(__file__).resolve().parents[1] / "README.md").read_text(encoding="utf-8")
            cutoff = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
            try:
                prepare_current_operation_gallery(db, readme, opaque_operation=argv[1], cutoff=cutoff,
                                                  review_enabled=True)
            except Unavailable:
                ready = False
    except (ValueError, OSError, TypeError, KeyError, FirestoreError):
        raise SystemExit("Exact Preview operation wait unavailable.") from None
    # Review-only result; never exports an authorization to write/publish.
    print("authoritative-ready" if ready else "deferred")


if __name__ == "__main__":
    import os
    import sys
    main(sys.argv, os.environ)
