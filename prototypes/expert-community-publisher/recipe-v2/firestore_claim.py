"""Firestore-backed V2 claim prototype. The transport supplied here is emulator-only."""
from dataclasses import replace
from datetime import timedelta
from hashlib import sha256
import json
import re
from urllib.request import Request, urlopen

from backup_routing import Dispatch, Route, route_request
from firestore_server import native_erasure_writer_paths, native_erasure_row_is_absent
from publication_limits import utc_day
from validate_recipe import validate_recipe


class EmulatorFirestore:
    def __init__(self, port: int, project: str):
        if not 1 <= port <= 65535 or not re.fullmatch(r"demo-[a-z0-9-]{1,32}", project):
            raise ValueError("isolated demo Firestore emulator required")
        self.database = f"projects/{project}/databases/(default)"
        self.url = f"http://127.0.0.1:{port}/v1/{self.database}/documents"

    def request(self, operation, fields):
        payload = json.dumps(fields).encode()
        req = Request(self.url + ":" + operation, data=payload,
                      headers={"Content-Type": "application/json"}, method="POST")
        with urlopen(req, timeout=8) as response:
            return json.load(response)

    def path(self, path):
        return f"{self.database}/documents/{path}"


def _field(value):
    if type(value) is int:
        return {"integerValue": str(value)}
    if type(value) is str:
        return {"stringValue": value}
    raise ValueError("only typed worker fields may be stored")


def _int(fields, name):
    return int(fields[name]["integerValue"]) if name in fields else 0


def _str(fields, name):
    return fields.get(name, {}).get("stringValue", "")


def _write(path, **fields):
    return {"update": {"name": path, "fields": {k: _field(v) for k, v in fields.items()}}}


def claim_render(db, *, uid, job_id, raw_recipe, now, verified_email,
                 primary_available, backup_ready, receipt=None):
    """Atomically record a queue route, or charge and fence the first worker claim.

    UID and job ID are supplied by the trusted caller after authenticating the
    owner and resolving their immutable request. No worker I/O runs inside the
    transaction. An expired first claim is not re-issued by this operation;
    fenced failover after expiration belongs in a distinct operation.
    """
    if verified_email is not True:
        raise PermissionError("verified email required")
    if type(uid) is not str or not 1 <= len(uid) <= 128:
        raise ValueError("invalid authenticated owner")
    if type(job_id) is not str or not re.fullmatch(r"[a-zA-Z0-9_-]{1,100}", job_id):
        raise ValueError("invalid trusted job identifier")
    validate_recipe(raw_recipe)
    digest = sha256(json.dumps(raw_recipe, sort_keys=True, separators=(",", ":")).encode()).hexdigest()
    key = sha256(uid.encode()).hexdigest()
    day = utc_day(now)
    acct = db.path(f"expertV2QuotaAccount/{day}-{key}")
    shared = db.path(f"expertV2QuotaCommunity/{day}")
    job = db.path(f"expertV2TrustedJobs/{key}-{job_id}")
    erasures = [db.path("/".join(path)) for path in native_erasure_writer_paths(uid)]
    txn = db.request("beginTransaction", {})["transaction"]
    try:
        document_names = [acct, shared, job, *erasures]
        if receipt is not None:
            document_names.append(receipt[0])
        rows = db.request("batchGet", {"documents": document_names, "transaction": txn})
        if not all(native_erasure_row_is_absent(rows, name) for name in erasures):
            raise PermissionError("owner writer unavailable")
        if receipt is not None:
            current = next((r["found"].get("updateTime") for r in rows
                            if r.get("found", {}).get("name") == receipt[0]), None)
            if current != receipt[1]:
                raise ValueError("recipe slot changed before admission")
        data = {x["found"]["name"]: x["found"].get("fields", {}) for x in rows if "found" in x}
        account = _int(data.get(acct, {}), "requests")
        renders = _int(data.get(shared, {}), "renders")
        primary = _int(data.get(shared, {}), "primary")
        previous = data.get(job, {})
        status = _str(previous, "status")
        if previous and _str(previous, "digest") != digest:
            raise ValueError("job recipe cannot change")
        escaped_primary = (
            status == "claimed" and _str(previous, "provider") == "primary"
            and _int(previous, "generation") == 1
            and 0 < _int(previous, "expiresAt") <= int(now.timestamp())
            and not primary_available and backup_ready
        )
        if status in ("claimed", "ready", "published") and not escaped_primary:
            db.request("rollback", {"transaction": txn})
            return Dispatch(Route(_str(previous, "route")), None)
        if (status not in ("", "queued") and not escaped_primary) or (previous and not status):
            raise ValueError("invalid trusted job state")
        route = Route.BACKUP_QUEUED if status == "queued" or escaped_primary else Route.NEW
        result = route_request(route, account, renders, primary, verified_email=True,
                               primary_available=primary_available, backup_ready=backup_ready,
                               request_already_charged=status == "queued" or escaped_primary)
        r = result.reservation
        job_fields = dict(owner=key, digest=digest, route=result.route.value)
        if r is None:
            if status == "queued":
                db.request("rollback", {"transaction": txn})
                return result
            writes = [_write(acct, requests=account + 1),
                      _write(job, status="queued", **job_fields)]
        else:
            generation = 2 if escaped_primary else 1
            result = replace(result, generation=generation)
            expires = int((now + timedelta(minutes=3)).timestamp())
            writes = [
                _write(acct, requests=r.account_day),
                _write(shared, renders=r.render_day, primary=r.primary_day),
                _write(job, status="claimed", generation=generation, provider=r.provider.value,
                       expiresAt=expires, **job_fields),
            ]
        db.request("commit", {"transaction": txn, "writes": writes})
        return result
    except Exception:
        try:
            db.request("rollback", {"transaction": txn})
        except Exception:
            pass
        raise
