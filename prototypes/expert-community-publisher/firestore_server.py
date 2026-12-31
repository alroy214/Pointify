"""Small Firestore v1 server transport; local magic bearer exists only on demo loopback."""
from base64 import b64decode, b64encode
from contextlib import contextmanager
from contextvars import ContextVar
from dataclasses import dataclass
from datetime import datetime, timezone
from hashlib import sha256
import json
import os
import re
from time import monotonic
from urllib.request import Request, urlopen
from urllib.error import HTTPError
from uuid import uuid4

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
# Immutable request-local selector, shared only via the existing copied worker
# contexts after the strong server anchor has been validated. Not a Firestore
# transaction token: it is never sent upstream or logged.
_catalog_pin = ContextVar("pointify_library_server_read_time", default=None)


def _normalized_catalog_time(value):
    if type(value) is not str or not value.isascii() or STAMP.fullmatch(value) is None:
        raise FirestoreError("FAILED_PRECONDITION")
    base, fraction = value[:-1].split(".", 1) if "." in value else (value[:-1], "")
    # Firestore explicitly requires a microsecond-precision readTime selector.
    # A nonzero sub-microsecond value cannot be rounded to a different snapshot.
    if len(fraction) > 6 and any(c != "0" for c in fraction[6:]):
        raise FirestoreError("FAILED_PRECONDITION")
    try:
        datetime.fromisoformat(base)
    except ValueError:
        raise FirestoreError("FAILED_PRECONDITION") from None
    return base + "." + fraction[:6].ljust(6, "0") + "Z"


def _attest_catalog_time(result, pin=None):
    if type(result) is not list or not result:
        raise FirestoreError("FAILED_PRECONDITION")
    stamps = tuple(_normalized_catalog_time(row.get("readTime") if type(row) is dict else None)
                   for row in result)
    expected = stamps[0] if pin is None else pin
    if any(stamp != expected for stamp in stamps):
        raise FirestoreError("FAILED_PRECONDITION")
    return expected


def _catalog_anchor_body(db, local):
    return {"documents": [db.path(("config", "community"))],
            "transaction": local, "mask": {"fieldPaths": ["enabled", "publicReadEnabled"]}}


def _catalog_anchor_time(db, result):
    pin = _attest_catalog_time(result)
    if (len(result) != 1 or set(result[0]) != {"found", "readTime"}
            or type(result[0]["found"]) is not dict):
        raise FirestoreError("FAILED_PRECONDITION")
    doc = result[0]["found"]
    if (not {"name", "updateTime", "fields"} <= set(doc)
            or set(doc) - {"name", "updateTime", "fields", "createTime"}
            or doc["name"] != db.path(("config", "community"))
            or type(doc["updateTime"]) is not str or STAMP.fullmatch(doc["updateTime"]) is None
            or type(doc["fields"]) is not dict
            or not set(doc["fields"]) <= {"enabled", "publicReadEnabled"}
            or any(type(v) is not dict or set(v) != {"booleanValue"} or type(v["booleanValue"]) is not bool
                   for v in doc["fields"].values())):
        raise FirestoreError("FAILED_PRECONDITION")
    return pin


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
                 downstream_outcome_key=None, downstream_outcome_deadline=None, catalog_read_time=False,
                 creator_guest_alias=None):
        require(bool(re.fullmatch(r"[a-z][a-z0-9-]{4,29}", project)), "invalid Firestore project")
        require(quota_project is None or (quota_project == project and not emulator),
                "quota project must match the live Firestore project")
        self.quota_project = quota_project
        require(type(catalog_snapshot) is bool and (not catalog_snapshot or (
            project == "pointify-community-preview" and read_deadline is not None and not emulator
        )), "invalid catalog read scope")
        self.read_deadline = read_deadline
        self.catalog_snapshot = catalog_snapshot
        require(creator_guest_alias is None or (
            type(creator_guest_alias) is str and re.fullmatch(r"[a-f0-9]{32}", creator_guest_alias) is not None
            and project == "pointify-community-preview" and not emulator and not catalog_snapshot
            and catalog_read_time is True and type(read_deadline) in (int, float)
            and 0 < read_deadline - monotonic() <= 20
            and downstream_outcome_key is None and downstream_outcome_deadline is None
        ), "invalid creator guest read scope")
        self.creator_guest_alias = creator_guest_alias
        self.creator_guest_dependencies = None
        if creator_guest_alias is not None:
            from creator_guest_transport_scope import CreatorGuestDependencies
            self.creator_guest_dependencies = CreatorGuestDependencies()
        self.creator_guest_enrollment_uid = None
        self.creator_guest_enrollment_generation = None
        self.creator_guest_canonical_alias = None
        self.creator_guest_owner = None
        self.creator_guest_publication = None
        self.creator_guest_scanned_publications = set()
        self.creator_guest_scanned_expert_rows = {}
        require(type(catalog_read_time) is bool and (not catalog_read_time or catalog_snapshot or creator_guest_alias is not None),
                "invalid catalog readTime scope")
        self.catalog_read_time = catalog_read_time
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
            elif self.creator_guest_alias is not None:
                from creator_guest_transport_scope import allows_creator_guest_operation
                permitted = allows_creator_guest_operation(method, suffix, body,
                    alias=self.creator_guest_alias, owner=self.creator_guest_owner,
                    publication=self.creator_guest_publication, enrollment_uid=self.creator_guest_enrollment_uid,
                    enrollment_generation=self.creator_guest_enrollment_generation,
                    canonical_alias=self.creator_guest_canonical_alias, deps=self.creator_guest_dependencies)
            elif self.catalog_snapshot:
                from firebase_library_transport_scope import allows_catalog_operation
                permitted = allows_catalog_operation(method, suffix, body)
            else:
                permitted = (method == "POST" and suffix in (":beginTransaction", ":batchGet", ":rollback")
                             and type(body) is dict
                             and (body == {"options": {"readOnly": {}}} if suffix == ":beginTransaction"
                                  else bool(body.get("transaction"))))
            if not permitted:
                raise FirestoreError("READ_SCOPE")
            _remaining_read_time(deadline)
        pin = None
        if self.catalog_read_time:
            scope = _catalog_pin.get()
            if (ambient is None or type(scope) is not tuple or len(scope) != 3
                    or scope[0] is not self or suffix not in (":batchGet", ":runQuery")
                    or type(body) is not dict or body.get("transaction") != scope[1]):
                raise FirestoreError("READ_SCOPE")
            pin = scope[2]
            if pin is None and (suffix != ":batchGet" or body != _catalog_anchor_body(self, scope[1])):
                raise FirestoreError("READ_SCOPE")
            # The original exact transaction-shaped allowlist ran above. Only
            # this private adapter replaces its local selector on the wire.
            body = {key: value for key, value in body.items() if key != "transaction"}
            if pin is not None:
                body["readTime"] = pin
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
            result = json.loads(data)
            if self.catalog_read_time and pin is not None:
                _attest_catalog_time(result, pin)
                _remaining_read_time(deadline)
                if (self.creator_guest_alias is not None and suffix == ":runQuery"
                        and body.get("structuredQuery", {}).get("from") == [{"collectionId": "expertV2PublicMedia"}]):
                    self._record_creator_guest_expert_scan(result)
            return result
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

    def _creator_guest_pinned(self, tx):
        scope = _catalog_pin.get()
        return (self.creator_guest_alias is not None and type(scope) is tuple and len(scope) == 3
                and scope[0] is self and scope[1] == tx and scope[2] is not None)

    def read_creator_guest_witnesses(self, tx, specs):
        if not self._creator_guest_pinned(tx) or self.creator_guest_dependencies is None:
            raise FirestoreError("READ_SCOPE")
        return [self.read(tx, path, mask=list(mask), require_complete=True)[0] for path, mask in specs]

    def bind_creator_guest_enrollment_uid(self, uid, tx):
        if (not self._creator_guest_pinned(tx) or self.creator_guest_enrollment_uid is not None
                or type(uid) is not str or _ERASURE_UID.fullmatch(uid) is None):
            raise FirestoreError("READ_SCOPE")
        self.creator_guest_enrollment_uid = uid

    def bind_creator_guest_enrollment_generation(self, uid, generation, tx):
        if (not self._creator_guest_pinned(tx) or self.creator_guest_enrollment_uid != uid
                or self.creator_guest_enrollment_generation is not None
                or type(generation) is not int or not 0 < generation < 253402300800000):
            raise FirestoreError("READ_SCOPE")
        self.creator_guest_enrollment_generation = generation

    def bind_creator_guest_canonical_alias(self, canonical, tx):
        if (not self._creator_guest_pinned(tx) or self.creator_guest_enrollment_generation is None
                or self.creator_guest_canonical_alias is not None or canonical == self.creator_guest_alias
                or type(canonical) is not str or re.fullmatch(r"[a-f0-9]{32}", canonical) is None):
            raise FirestoreError("READ_SCOPE")
        self.creator_guest_canonical_alias = canonical

    def bind_creator_guest_owner(self, alias, uid, tx):
        scope = _catalog_pin.get()
        if (self.creator_guest_alias != alias or self.creator_guest_alias is None
                or self.creator_guest_owner is not None or uid != self.creator_guest_enrollment_uid
                or self.creator_guest_enrollment_generation is None or type(uid) is not str or _ERASURE_UID.fullmatch(uid) is None
                or type(scope) is not tuple or len(scope) != 3 or scope[0] is not self or scope[1] != tx
                or scope[2] is None):
            raise FirestoreError("READ_SCOPE")
        self.creator_guest_dependencies.bind_owner(uid, self.creator_guest_enrollment_generation)
        self.creator_guest_owner = uid

    def _record_creator_guest_expert_scan(self, rows):
        if self.creator_guest_owner is None:
            raise FirestoreError("READ_SCOPE")
        owner_key = sha256(self.creator_guest_owner.encode("ascii")).hexdigest()
        prefix = self.prefix + "/expertV2PublicMedia/"
        for row in rows:
            if "document" not in row:
                continue
            doc = row["document"]
            if type(doc) is not dict or type(doc.get("name")) is not str or not doc["name"].startswith(prefix) or type(doc.get("fields")) is not dict:
                raise FirestoreError("READ_SCOPE")
            ident, values = doc["name"][len(prefix):], doc["fields"]
            if re.fullmatch(r"[a-f0-9]{64}", ident) is None or values.get("ownerKey") != {"stringValue": owner_key}:
                raise FirestoreError("READ_SCOPE")
            if values.get("status") == {"stringValue": "published"} and values.get("publicationVisibility", {"stringValue": "visible"}) == {"stringValue": "visible"}:
                if ident in self.creator_guest_scanned_publications or len(self.creator_guest_scanned_publications) >= 128:
                    raise FirestoreError("READ_SCOPE")
                self.creator_guest_scanned_publications.add(ident)
                self.creator_guest_scanned_expert_rows[ident] = (doc.get("createTime"), doc.get("updateTime"), decode_fields(values))

    def bind_creator_guest_expert_batch(self, rows, owner_key, tx):
        # All attribution selectors must come from actual same-owner scan rows in
        # the current readTime scope. No arbitrary IDs or stale account generation.
        from firebase_gallery_catalog import timestamp
        scope = _catalog_pin.get()
        generation = self.creator_guest_enrollment_generation
        if (self.creator_guest_owner is None or type(generation) is not int or generation <= 0
                or owner_key != sha256(self.creator_guest_owner.encode("ascii")).hexdigest()
                or type(scope) is not tuple or len(scope) != 3 or scope[0] is not self or scope[1] != tx
                or scope[2] is None or type(rows) is not list or not 1 <= len(rows) <= 8):
            raise FirestoreError("READ_SCOPE")
        seconds, milli = divmod(generation, 1000)
        born = timestamp(datetime.fromtimestamp(seconds, timezone.utc).strftime("%Y-%m-%dT%H:%M:%S")+f".{milli:03d}Z")
        ids = []
        for row in rows:
            if type(row) is not tuple or len(row) != 4:
                raise FirestoreError("READ_SCOPE")
            ident, created, version, data = row
            if (type(ident) is not str or ident in ids or ident not in self.creator_guest_scanned_publications
                    or self.creator_guest_scanned_expert_rows.get(ident) != (created, version, data)
                    or type(data) is not dict or not data.keys() <= {"ownerKey", "status", "publicationVisibility", "publishedAt"}
                    or data.get("ownerKey") != owner_key or data.get("status") != "published" or data.get("publicationVisibility", "visible") != "visible"
                    or timestamp(created) < born or timestamp(version) < timestamp(created)):
                raise FirestoreError("READ_SCOPE")
            date = data.get("publishedAt")
            if "publishedAt" in data and (type(date) is not Timestamp or timestamp(date.value) < born
                                          or timestamp(date.value) > timestamp(version)):
                raise FirestoreError("READ_SCOPE")
            ids.append(ident)
        self.creator_guest_dependencies.expert_batch = tuple(ids)
        self.creator_guest_publication = ids[0] if len(ids) == 1 else None

    def bind_creator_guest_expert(self, publication, owner_key, tx):
        scope = _catalog_pin.get()
        if (self.creator_guest_owner is None or type(publication) is not str
                or re.fullmatch(r"[a-f0-9]{64}", publication) is None
                or publication not in self.creator_guest_scanned_publications
                or owner_key != sha256(self.creator_guest_owner.encode("ascii")).hexdigest()
                or type(scope) is not tuple or len(scope) != 3 or scope[0] is not self or scope[1] != tx
                or scope[2] is None):
            raise FirestoreError("READ_SCOPE")
        self.creator_guest_publication = publication

    def read_creator_guest_expert_media(self, tx, rows, owner_key, check, *, note):
        """Sequential exact pairs after same-snapshot canonical owner attribution.

        Each pair contains at most two PNGs (256 KiB each, base64 JSON),
        well within the existing 1 MiB response cap for valid media. No
        parallel mutable selector, excess capacity, split, replay or fallback.
        """
        from creator_guest_transport_scope import EXPERT_MEDIA
        from firebase_gallery_attribution import resolve_expert_owners_exact
        from firebase_gallery_catalog import Unavailable

        deps = self.creator_guest_dependencies
        if deps is None or deps.expert_media_pair:
            raise FirestoreError("READ_SCOPE")
        self.bind_creator_guest_expert_batch(rows, owner_key, tx)
        admitted = deps.expert_batch  # immutable exact selectors, not caller-mutated rows
        try:
            pairs = [(ident, owner_key) for ident in admitted]
            resolved = resolve_expert_owners_exact(self, tx, pairs, check, note=note)
            if (set(resolved) != {ident for ident, _ in pairs}
                    or any(uid != self.creator_guest_owner for uid in resolved.values())):
                raise Unavailable()
            for offset in range(0, len(admitted), 2):
                check()
                ids = admitted[offset:offset + 2]
                if len(ids) == 1:
                    self.bind_creator_guest_expert(ids[0], owner_key, tx)
                else:
                    self.creator_guest_publication = None
                    deps.expert_media_pair = ids
                try:
                    note("expert-selected-assets")
                    assets = self.read(tx, *(("expertV2PublicMedia", ident) for ident in ids),
                                       mask=list(EXPERT_MEDIA), require_complete=True)
                finally:
                    deps.expert_media_pair = ()
                    self.creator_guest_publication = None
                if len(assets) != len(ids) or any(row is not None and
                        not row.fields.keys() <= set(EXPERT_MEDIA) for row in assets):
                    raise Unavailable()
                check()
                yield from assets
        finally:
            deps.expert_media_pair = ()
            deps.expert_batch = ()
            self.creator_guest_publication = None

    def _transact_catalog_read_time(self, callback, *, read_only):
        if (read_only is not True or gallery_read_deadline() is None
                or (self.creator_guest_alias is not None and self.creator_guest_enrollment_uid is not None)
                or _catalog_pin.get() is not None):
            raise FirestoreError("READ_SCOPE")
        local = uuid4().hex
        opening = _catalog_pin.set((self, local, None))
        try:
            anchor = self.request("POST", ":batchGet", _catalog_anchor_body(self, local))
            pin = _catalog_anchor_time(self, anchor)
            _remaining_read_time(min(gallery_read_deadline(), self.read_deadline))
            pinned = _catalog_pin.set((self, local, pin))
            try:
                outcome, writes = callback(local)
                if type(writes) is not list or writes:
                    raise FirestoreError("READ_SCOPE")
                _remaining_read_time(min(gallery_read_deadline(), self.read_deadline))
                return outcome
            finally:
                _catalog_pin.reset(pinned)
        finally:
            _catalog_pin.reset(opening)
        # No begin/rollback/commit or ABORTED retry: the strong server anchor
        # is the complete scope and cannot escape this request.

    def transact(self, callback, *, read_only=False):
        if self.catalog_read_time:
            return self._transact_catalog_read_time(callback, read_only=read_only)
        options = {"readOnly": {}} if read_only else {"readWrite": {}}
        for attempt in range(4):
            tx = self.request("POST", ":beginTransaction", {"options": options})["transaction"]
            try:
                outcome, writes = callback(tx)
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
