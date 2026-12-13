"""Disabled-by-default public Google status refresh for the #198 provider."""
from datetime import date
from email.utils import parsedate_to_datetime
import http.client
import json
import re
import ssl
from threading import Lock
from time import monotonic, time

from preview_google_keystore_provider import AuthenticatedGoogleStatus

_HOST = "android.googleapis.com"
_PATH = "/attestation/status"
_SERIAL = re.compile(r"[a-f1-9][a-f0-9]{0,127}")
_NUM = re.compile(r"0|[1-9][0-9]{0,8}")
_DATE = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}")
_REASONS = {"UNSPECIFIED", "KEY_COMPROMISE", "CA_COMPROMISE", "SUPERSEDED", "SOFTWARE_FLAW"}
_MAX_BYTES = 2 * 1024 * 1024
_MAX_SERIALS = 50_000
_MAX_AGE = 3600
_IO_TIMEOUT = 4
_REFRESH_BUDGET = 9
_RETRY_FLOOR = 30


def _unique(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("duplicate status field")
        result[key] = value
    return result


def _parse(raw):
    data = json.loads(raw.decode("utf-8"), object_pairs_hook=_unique)
    if type(data) is not dict or data.keys() != {"entries"}:
        raise ValueError("invalid status feed")
    entries = data["entries"]
    if type(entries) is not dict or not 1 <= len(entries) <= _MAX_SERIALS:
        raise ValueError("invalid status entries")
    for serial, row in entries.items():
        if (not _SERIAL.fullmatch(serial) or type(row) is not dict or not row.keys() <=
                {"status", "expires", "reason", "comment"} or row.get("status") not in ("REVOKED", "SUSPENDED")):
            raise ValueError("invalid certificate status row")
        if "expires" in row:
            expiry = row["expires"]
            if type(expiry) is not str or not _DATE.fullmatch(expiry):
                raise ValueError("invalid status expiry")
            date.fromisoformat(expiry)  # Retain even expired listed serials until Google removes them.
        if "reason" in row and (type(row["reason"]) is not str or row["reason"] not in _REASONS):
            raise ValueError("invalid revocation reason")
        if "comment" in row and (type(row["comment"]) is not str or len(row["comment"]) > 140):
            raise ValueError("invalid status comment")
    return frozenset(entries)


def _header(response, key, default=None):
    values = [value for name, value in response.getheaders() if name.lower() == key]
    if len(values) > 1:
        raise ValueError("repeated status header")
    return values[0] if values else default


def _freshness(response, wall):
    content_type = _header(response, "content-type", "").lower().replace(" ", "")
    if content_type not in ("application/json", "application/json;charset=utf-8"):
        raise ValueError("invalid status type")
    if _header(response, "content-encoding", "identity") != "identity":
        raise ValueError("compressed status feed")
    if _header(response, "transfer-encoding", "") not in ("", "chunked"):
        raise ValueError("unsupported status framing")
    if _header(response, "transfer-encoding") and _header(response, "content-length"):
        raise ValueError("ambiguous status framing")
    directives = [part.strip() for part in _header(response, "cache-control", "").lower().split(",")]
    max_ages = [part.partition("=")[2] for part in directives if part.partition("=")[0] == "max-age"]
    if (any(part.partition("=")[0] in ("no-store", "no-cache") for part in directives)
            or len(max_ages) != 1 or not _NUM.fullmatch(max_ages[0])):
        raise ValueError("invalid status caching")
    stamped = parsedate_to_datetime(_header(response, "date", ""))
    if stamped.tzinfo is None:
        raise ValueError("status date must be absolute")
    server = int(stamped.timestamp())
    age_field = _header(response, "age", "0")
    if server <= 0 or server > wall + 30 or not _NUM.fullmatch(age_field):
        raise ValueError("invalid status age")
    age = max(0, wall - server, int(age_field))
    lifetime = min(int(max_ages[0]), _MAX_AGE)
    if age >= lifetime:
        raise ValueError("stale status response")
    return wall - age, lifetime - age


def _read_status():
    started = monotonic()
    # Uses the system trust store and check_hostname with fixed SNI. No proxies,
    # redirects, authorization, credentials, or per-device input are accepted.
    context = ssl.create_default_context()
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    conn = http.client.HTTPSConnection(_HOST, 443, timeout=_IO_TIMEOUT, context=context)
    try:
        conn.request("GET", _PATH, headers={"Accept": "application/json", "Accept-Encoding": "identity"})
        with conn.getresponse() as response:
            if response.status != 200:
                raise ValueError("status feed unavailable")
            received_wall = int(time())
            stamped, remaining = _freshness(response, received_wall)
            declared = _header(response, "content-length")
            if declared is not None and (not _NUM.fullmatch(declared) or not 1 <= int(declared) <= _MAX_BYTES):
                raise ValueError("invalid status size")
            data = bytearray()
            while True:
                if monotonic() - started >= _REFRESH_BUDGET:
                    raise TimeoutError("status refresh exceeded elapsed allowance")
                chunk = response.read1(min(65536, _MAX_BYTES + 1 - len(data)))
                if not chunk:
                    break
                data.extend(chunk)
                if len(data) > _MAX_BYTES:
                    raise ValueError("status feed is too large")
            if declared is not None and int(declared) != len(data):
                raise ValueError("incomplete status feed")
            serials = _parse(data)
            if monotonic() - started >= _REFRESH_BUDGET:
                raise TimeoutError("status refresh exceeded elapsed allowance")
            return AuthenticatedGoogleStatus(stamped, serials), min(remaining, received_wall + remaining - int(time()))
    finally:
        conn.close()


class GoogleKeystoreStatusCache:
    """Call refresh from trusted operations scheduling; verification never makes network calls."""

    def __init__(self, *, enabled=False):
        self._enabled = enabled is True
        self._lock = Lock()
        self._busy = False
        self._next_attempt = 0.0
        self._record = None

    def refresh(self):
        if not self._enabled:
            return False
        with self._lock:
            now = monotonic()
            if self._busy or now < self._next_attempt:
                return False
            self._busy = True
            self._record = None
            self._next_attempt = now + _RETRY_FLOOR
        try:
            snapshot, remaining = _read_status()
            if remaining <= 0:
                return False
            with self._lock:
                self._record = (snapshot, monotonic() + remaining)
            return True
        except Exception:
            return False
        finally:
            with self._lock:
                self._busy = False

    def next_refresh_in(self):
        """Trusted worker scheduling only; respects provider max-age and retry floor."""
        with self._lock:
            now = monotonic()
            if not self._enabled:
                return _MAX_AGE
            due = self._record[1] if self._record is not None else now + _RETRY_FLOOR
            return max(1.0, self._next_attempt - now, due - now)

    def __call__(self):
        with self._lock:
            record = self._record if self._enabled and not self._busy else None
        if record is None:
            return None
        snapshot, deadline = record
        if monotonic() >= deadline or not 0 <= int(time()) - snapshot.fetched_epoch < _MAX_AGE:
            return None
        return snapshot
