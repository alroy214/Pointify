"""Small Firestore v1 server transport; local magic bearer exists only on demo loopback."""
from base64 import b64decode, b64encode
from contextlib import contextmanager
from contextvars import ContextVar
from dataclasses import dataclass
from hashlib import sha256
import json
import os
import re
from time import monotonic
from urllib.request import Request, urlopen
from urllib.error import HTTPError

from expert_media_ingest import require

STAMP = re.compile(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,9})?Z")
_ERASURE_UID = re.compile(r"[A-Za-z0-9_-]{1,128}")


def native_erasure_operation_path(uid):
    """Canonical native intake key; must match the Firebase client and Rules."""
    if type(uid) is not str or _ERASURE_UID.fullmatch(uid) is None:
        raise ValueError("invalid native erasure subject")
    key = sha256(("pointify-preview-erasure:" + uid).encode("ascii")).hexdigest()
    return "communityAccountErasureOperations", key


def native_erasure_row_is_absent(rows, name):
    """Only an explicit Firestore missing row opens the writer.

    Present (including an incomplete/unknown receipt), omitted, duplicate or
    malformed observations all fail closed. The containing transaction must
    read this row before committing any owner-affiliated write.
    """
    if type(rows) is not list:
        return False
    missing, found = 0, 0
    for row in rows:
        if type(row) is not dict:
            return False
        doc, absent = row.get("found"), row.get("missing")
        if doc is not None:
            if type(doc) is not dict or type(doc.get("name")) is not str or absent is not None:
                return False
            found += doc["name"] == name
        elif type(absent) is str:
            missing += absent == name
        else:
            return False
    return missing == 1 and found == 0


@dataclass(frozen=True, slots=True)
class Timestamp:
    value: str


@dataclass(frozen=True, slots=True)
class Document:
    version: str
    fields: dict


class FirestoreError(RuntimeError):
    def __init__(self, code, *, deadline_origin="unknown"):
        super().__init__(code)
        self.code = code
        self.deadline_origin = (deadline_origin if code == "DEADLINE_EXCEEDED"
                                and deadline_origin in ("local-budget", "upstream-http") else "unknown")


_gallery_deadline = ContextVar("gallery_read_deadline", default=None)


def gallery_read_deadline():
    return _gallery_deadline.get()


@contextmanager
def gallery_deadline_scope(deadline):
    previous = gallery_read_deadline()
    token = _gallery_deadline.set(deadline if previous is None else min(previous, deadline))
    try:
        yield
    finally:
        _gallery_deadline.reset(token)


def _remaining_read_time(deadline):
    remaining = deadline - monotonic()
    if remaining <= 0:
        raise FirestoreError("DEADLINE_EXCEEDED", deadline_origin="local-budget")
    return remaining


def _bounded_reply(reply, size, deadline):
    result = bytearray()
    while len(result) < size:
        _remaining_read_time(deadline)
        chunk = reply.read1(min(65536, size - len(result)))
        _remaining_read_time(deadline)
        if not chunk:
            break
        result.extend(chunk)
    return bytes(result)


def encode(value):
    if type(value) is bool:
        return {"booleanValue": value}
    if type(value) is int:
        return {"integerValue": str(value)}
    if type(value) is float:
        return {"doubleValue": value}
    if type(value) is str:
        return {"stringValue": value}
    if type(value) is bytes:
        return {"bytesValue": b64encode(value).decode("ascii")}
    if type(value) is Timestamp:
        require(bool(STAMP.fullmatch(value.value)), "invalid timestamp")
        return {"timestampValue": value.value}
    if type(value) is dict:
        return {"mapValue": {"fields": fields(value)}}
    if type(value) is list:
        return {"arrayValue": {"values": [encode(v) for v in value]}}
    if value is None:
        return {"nullValue": None}
    raise TypeError("unsupported document field type")


def fields(data):
    return {k: encode(v) for k, v in data.items()}


def decode(encoded):
    key, value = next(iter(encoded.items()))
    if key == "integerValue":
        return int(value)
    if key == "bytesValue":
        return b64decode(value, validate=True)
    if key == "timestampValue":
        return Timestamp(value)
    if key == "mapValue":
        return decode_fields(value.get("fields", {}))
    if key == "arrayValue":
        return [decode(item) for item in value.get("values", [])]
    return value


def decode_fields(data):
    return {k: decode(v) for k, v in data.items()}


class Firestore:
    def __init__(self, project, *, oauth_token=None, emulator=False, quota_project=None, read_deadline=None, catalog_snapshot=False,
                 downstream_outcome_key=None, downstream_outcome_deadline=None, catalog_attribution_v2=False):
        require(bool(re.fullmatch(r"[a-z][a-z0-9-]{4,29}", project)), "invalid Firestore project")
        require(quota_project is None or (quota_project == project and not emulator),
                "quota project must match the live Firestore project")
        self.quota_project = quota_project
        require(type(catalog_snapshot) is bool and (not catalog_snapshot or (
            project == "pointify-community-preview" and read_deadline is not None and not emulator
        )), "invalid catalog read scope")
        self.read_deadline = read_deadline
        self.catalog_snapshot = catalog_snapshot
        require(type(catalog_attribution_v2) is bool and (not catalog_attribution_v2 or catalog_snapshot),
                "invalid creator attribution scope")
        self.catalog_attribution_v2 = catalog_attribution_v2
        self._catalog_creator_transaction = None
        self._catalog_creator_read = None
        require((downstream_outcome_key is None and downstream_outcome_deadline is None) or (
            project == "pointify-community-preview" and not emulator and read_deadline is None and not catalog_snapshot
            and type(downstream_outcome_key) is str and re.fullmatch(r"[a-f0-9]{64}", downstream_outcome_key)
            and type(downstream_outcome_deadline) in (int, float)
            and 0 < downstream_outcome_deadline - monotonic() <= 40
        ), "invalid downstream outcome write scope")
        self.downstream_outcome_key = downstream_outcome_key
        self.downstream_outcome_deadline = downstream_outcome_deadline
        self.prefix = f"projects/{project}/databases/(default)/documents"
        if emulator:
            host = os.environ.get("FIRESTORE_EMULATOR_HOST", "")
            require(project.startswith("demo-") and bool(re.fullmatch(r"127\.0\.0\.1:[1-9]\d{1,4}", host)),
                    "admin test transport requires demo loopback")
            self.url = f"http://{host}/v1/{self.prefix}"
            self.token = lambda: "owner"
        else:
            require(callable(oauth_token), "server OAuth required")
            self.url = f"https://firestore.googleapis.com/v1/{self.prefix}"
            self.token = oauth_token

    def _downstream_operation(self, method, suffix, body):
        # This separate bounded transport may change only one exact outcome row.
        if method != "POST" or type(body) is not dict:
            return False
        if suffix == ":beginTransaction":
            return body == {"options": {"readWrite": {}}}
        if type(body.get("transaction")) is not str or not body["transaction"]:
            return False
        if suffix == ":rollback":
            return set(body) == {"transaction"}
        if suffix == ":batchGet":
            return (set(body) <= {"documents", "transaction", "mask"}
                    and type(body.get("documents")) is list and bool(body["documents"])
                    and all(type(name) is str and name.startswith(self.prefix + "/") for name in body["documents"]))
        if (suffix != ":commit" or set(body) != {"transaction", "writes"}
                or type(body["writes"]) is not list or len(body["writes"]) != 1):
            return False
        change = body["writes"][0]
        if type(change) is not dict or set(change) != {"update", "currentDocument"}:
            return False
        update, guard = change["update"], change["currentDocument"]
        expected = self.prefix + "/regularGalleryDownstreamOutcome/" + self.downstream_outcome_key
        return (type(update) is dict and set(update) == {"name", "fields"} and update["name"] == expected
                and type(update["fields"]) is dict
                and update["fields"].get("wireHash") == {"stringValue": self.downstream_outcome_key}
                and ((type(guard) is dict and set(guard) == {"exists"} and guard["exists"] is False)
                     or (type(guard) is dict and set(guard) == {"updateTime"}
                    and type(guard["updateTime"]) is str and STAMP.fullmatch(guard["updateTime"]) is not None)))

    def _read_catalog_creator_extension(self, method, suffix, body, scope):
        from firebase_library_expert_attribution_scope import allows_expert_attribution_extension
        if (self.catalog_attribution_v2 is not True or self._catalog_creator_transaction is None
                or body.get("transaction") != self._catalog_creator_transaction
                or self._catalog_creator_read is not None
                or not allows_expert_attribution_extension(method, suffix, body, scope=scope, enabled=True)):
            raise FirestoreError("READ_SCOPE")
        self._catalog_creator_read = (method, suffix, body, scope)
        try:
            return self.request(method, suffix, body)
        finally:
            self._catalog_creator_read = None

    def request(self, method, suffix, body=None):
        ambient = gallery_read_deadline()
        deadline = self.read_deadline
        downstream_write = self.downstream_outcome_deadline is not None
        if downstream_write:
            if ambient is not None or not self._downstream_operation(method, suffix, body):
                raise FirestoreError("WRITE_SCOPE")
            deadline = self.downstream_outcome_deadline
        elif ambient is not None:
            deadline = ambient if deadline is None else min(ambient, deadline)
        if deadline is not None:
            if downstream_write:
                permitted = True  # separately admitted by exact path and CAS above
            elif self.catalog_snapshot:
                from firebase_library_transport_scope import allows_catalog_operation
                permitted = allows_catalog_operation(method, suffix, body)
                if (not permitted and self.catalog_attribution_v2 is True
                        and self._catalog_creator_read is not None):
                    from firebase_library_expert_attribution_scope import allows_expert_attribution_extension
                    extra_method, extra_suffix, extra_body, scope = self._catalog_creator_read
                    permitted = (method == extra_method and suffix == extra_suffix and body is extra_body
                                 and body.get("transaction") == self._catalog_creator_transaction
                                 and allows_expert_attribution_extension(method, suffix, body, scope=scope, enabled=True))
            else:
                permitted = (method == "POST" and suffix in (":beginTransaction", ":batchGet", ":rollback")
                             and type(body) is dict
                             and (body == {"options": {"readOnly": {}}} if suffix == ":beginTransaction"
                                  else bool(body.get("transaction"))))
            if not permitted:
                raise FirestoreError("READ_SCOPE")
            _remaining_read_time(deadline)
        token = self.token()
        require(isinstance(token, str) and token and (token != "owner" or self.url.startswith("http://127.0.0.1:")),
                "invalid server bearer")
        headers = {"Authorization": "Bearer " + token, "Content-Type": "application/json"}
        if self.quota_project is not None:
            headers["x-goog-user-project"] = self.quota_project
        request = Request(self.url + suffix, method=method,
                          headers=headers,
                          data=None if body is None else json.dumps(body, allow_nan=False).encode())
        try:
            timeout = 20 if deadline is None else min(4, _remaining_read_time(deadline))
            size = 1_048_577 if self.read_deadline is not None or downstream_write else 12_000_000
            with urlopen(request, timeout=timeout) as reply:
                data = reply.read(size) if ambient is None and not downstream_write else _bounded_reply(reply, size, deadline)
            if deadline is not None:
                _remaining_read_time(deadline)
            if self.read_deadline is not None or downstream_write:
                if len(data) > 1_048_576:
                    raise FirestoreError("READ_CAP")
            return json.loads(data)
        except HTTPError as err:
            # No request content, credentials, or upstream diagnostics in user-facing errors.
            if deadline is not None:
                _remaining_read_time(deadline)
            raw = err.read(8192) if ambient is None and not downstream_write else _bounded_reply(err, 8192, deadline)
            if deadline is not None:
                _remaining_read_time(deadline)
            response = json.loads(raw)
            status = response.get("error", {}).get("status", str(err.code))
            # Only an actual typed HTTP response can authorize a bounded expert pair split.
            origin = "upstream-http" if status == "DEADLINE_EXCEEDED" else "unknown"
            raise FirestoreError(status, deadline_origin=origin) from None

    def path(self, segments):
        require(all(isinstance(s, str) and re.fullmatch(r"[^/\x00-\x1f\x7f]{1,200}", s)
                    and s not in (".", "..") for s in segments), "invalid document identifier")
        return self.prefix + "/" + "/".join(segments)

    def read(self, transaction, *documents, mask=None, require_complete=False):
        if not documents:
            return []
        names = [self.path(path) for path in documents]
        body = {"documents": names, "transaction": transaction}
        if mask is not None:
            body["mask"] = {"fieldPaths": mask}
        result = self.request("POST", ":batchGet", body)
        found = {}
        observed = set()
        if require_complete and (type(result) is not list or len(result) != len(names)):
            raise ValueError("incomplete Firestore batch read")
        for item in result:
            if require_complete:
                if type(item) is not dict or not item.get("readTime"):
                    raise ValueError("unattested Firestore batch row")
                has_found, has_missing = "found" in item, "missing" in item
                if has_found == has_missing:
                    raise ValueError("unattested Firestore batch row")
                name = item["found"]["name"] if has_found else item["missing"]
                if name not in names or name in observed:
                    raise ValueError("unexpected Firestore batch row")
                observed.add(name)
            if "found" in item:
                doc = item["found"]
                found[doc["name"]] = Document(doc["updateTime"], decode_fields(doc["fields"]))
        return [found.get(name) for name in names]

    def native_writer_open(self, transaction, uid):
        if not transaction:
            raise ValueError("native erasure writer fence must be read in the write transaction")
        name = self.path(native_erasure_operation_path(uid))
        rows = self.request("POST", ":batchGet", {"documents": [name], "transaction": transaction})
        return native_erasure_row_is_absent(rows, name)

    def newest_expert(self, transaction, limit, after_at=None, after_id=None):
        direction = "DESCENDING"
        query = {"from": [{"collectionId": "expertCatalog"}], "limit": limit,
                 "orderBy": [{"field": {"fieldPath": field}, "direction": direction}
                             for field in ("createdAt", "__name__")]}
        if after_at is not None:
            query["startAt"] = {"values": [encode(after_at), {"referenceValue": self.path(("expertCatalog", after_id))}],
                                "before": False}
        entries = self.request("POST", ":runQuery", {"structuredQuery": query, "transaction": transaction})
        return [(entry["document"]["name"].split("/")[-1],
                 decode_fields(entry["document"]["fields"]))
                for entry in entries if "document" in entry]

    def write(self, path, values, *, exists=None, version=None):
        result = {"update": {"name": self.path(path), "fields": fields(values)}}
        if version is not None:
            result["currentDocument"] = {"updateTime": version}
        elif exists is not None:
            result["currentDocument"] = {"exists": exists}
        return result

    def transact(self, callback, *, read_only=False):
        options = {"readOnly": {}} if read_only else {"readWrite": {}}
        for attempt in range(4):
            tx = self.request("POST", ":beginTransaction", {"options": options})["transaction"]
            try:
                if self.catalog_attribution_v2:
                    if not read_only or self._catalog_creator_transaction is not None:
                        raise FirestoreError("READ_SCOPE")
                    self._catalog_creator_transaction = tx
                try:
                    outcome, writes = callback(tx)
                finally:
                    self._catalog_creator_transaction = None
                    self._catalog_creator_read = None
                if self.catalog_attribution_v2 and writes:
                    raise FirestoreError("READ_SCOPE")
                if writes:
                    self.request("POST", ":commit", {"transaction": tx, "writes": writes})
                else:
                    self.request("POST", ":rollback", {"transaction": tx})
                return outcome
            except BaseException as error:
                try:
                    self.request("POST", ":rollback", {"transaction": tx})
                except FirestoreError:
                    pass
                except OSError:
                    if not (read_only and self.catalog_snapshot):
                        raise
                    # Cleanup transport failure must not hide the first catalog read error.
                if isinstance(error, FirestoreError) and error.code == "ABORTED" and attempt != 3:
                    continue
                raise
        raise AssertionError("unreachable")
