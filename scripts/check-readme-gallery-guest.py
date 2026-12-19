#!/usr/bin/env python3
"""Read-only Preview guest query proof. Never publishes, identifies or downloads cursors."""

import datetime
import json
import re
import urllib.error
import urllib.request


PROJECT = "pointify-community-preview"
DATABASE = f"projects/{PROJECT}/databases/(default)/documents"
URL = f"https://firestore.googleapis.com/v1/{DATABASE}:runQuery"
LIMIT = 3
MAX_BYTES = 16_384
TIMEOUT_SECONDS = 10
TIMESTAMP = re.compile(r"(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(\d{1,9}))?Z")


class Unavailable(Exception):
    """A denied, invalid, or unavailable result is not an empty gallery."""


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def vector_publication_query():
    """Proposed gallery projection only. This function makes no live request.

    Only use with a reviewed server-enforced first-publication timestamp.
    Results exclude documents without this field; legacy completeness must
    be established separately, not inferred from a short or empty response.
    """
    return _vector_query("publishedAt")


def _vector_query(timestamp_field):
    return {
        "select": {"fields": [{"fieldPath": "status"}, {"fieldPath": timestamp_field}]},
        "from": [{"collectionId": "designs"}],
        "where": {"fieldFilter": {
            "field": {"fieldPath": "status"},
            "op": "EQUAL",
            "value": {"stringValue": "published"},
        }},
        "orderBy": [
            {"field": {"fieldPath": timestamp_field}, "direction": "DESCENDING"},
            {"field": {"fieldPath": "__name__"}, "direction": "DESCENDING"},
        ],
        "limit": LIMIT,
    }


def request():
    # Live diagnostic only: the legacy count proves no publication order.
    query = _vector_query("createdAt")
    return urllib.request.Request(
        URL,
        data=json.dumps({"structuredQuery": query}).encode("utf-8"),
        headers={"Content-Type": "application/json", "Accept": "application/json"},
        method="POST",
    )


def checked_timestamp(value):
    match = TIMESTAMP.fullmatch(value) if isinstance(value, str) else None
    if not match:
        raise Unavailable()
    seconds, fraction = match.groups()
    try:
        datetime.datetime.strptime(seconds, "%Y-%m-%dT%H:%M:%S")
    except ValueError as error:
        raise Unavailable() from error
    return seconds, (fraction or "").ljust(9, "0")


def scan_expert_latest(fetch_page):
    """Offline contract for a trusted, snapshot-bound ordered Expert scan.

    The supplied adapter must verify visibility and attest actual exhaustion;
    the existing recent-ID index cannot implement this contract. The cursor
    is the previous page's final (normalized timestamp, ID), newest first.
    """
    size, max_pages = 20, 10
    cursor, seen, selected = None, set(), []
    for _ in range(max_pages):
        response = fetch_page(cursor, size)
        if type(response) is not tuple or len(response) != 2:
            raise Unavailable()
        rows, exhausted = response
        if type(rows) is not list or len(rows) > size or type(exhausted) is not bool:
            raise Unavailable()
        if not rows and not exhausted:
            raise Unavailable()
        for row in rows:
            if type(row) is not tuple or len(row) != 3:
                raise Unavailable()
            identifier, timestamp, visible = row
            if (type(identifier) is not str or not re.fullmatch(r"[0-9a-f]{64}", identifier)
                    or identifier in seen or type(visible) is not bool):
                raise Unavailable()
            key = checked_timestamp(timestamp), identifier
            if cursor is not None and key >= cursor:
                raise Unavailable()
            cursor = key
            seen.add(identifier)
            if visible and len(selected) < LIMIT:
                selected.append((identifier, timestamp))
        if len(selected) == LIMIT or exhausted:
            return selected
    raise Unavailable()


def latest_public_three(vector_rows, expert_rows):
    """Rank only eligible candidates from successful, complete source reads.

    Normalize each candidate upstream as (public_id, trusted_utc_timestamp).
    An unavailable source is None; an authoritative empty source is [].
    Never substitute the current time or a different source's rows.
    """
    ordered = []
    for source, rows in zip(("vector", "expert"), (vector_rows, expert_rows), strict=True):
        if not isinstance(rows, list) or len(rows) > 20:
            raise ValueError(f"{source} source unavailable")
        seen = set()
        for row in rows:
            if not isinstance(row, tuple) or len(row) != 2:
                raise ValueError(f"{source} candidate invalid")
            doc_id, published = row
            if not isinstance(doc_id, str) or not doc_id or doc_id in seen:
                raise ValueError(f"{source} candidate identity invalid")
            seen.add(doc_id)
            ordered.append((checked_timestamp(published), source, doc_id))
    ordered.sort(reverse=True)
    return [(s, i) for _, s, i in ordered[:LIMIT]]


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise Unavailable()
        result[key] = value
    return result


def vector_candidates(body):
    """Read the proposed trusted publication projection, not the live count probe."""
    return _parse_vector_projection(body, "publishedAt")


def _parse_vector_projection(body, timestamp_field):
    if len(body) > MAX_BYTES:
        raise Unavailable()
    try:
        rows = json.loads(body, object_pairs_hook=unique_object)
    except (UnicodeError, ValueError) as error:
        raise Unavailable() from error
    if not isinstance(rows, list) or not rows or len(rows) > LIMIT + 1:
        raise Unavailable()

    seen = set()
    candidates = []
    previous = None
    prefix = DATABASE + "/designs/"
    for index, row in enumerate(rows):
        if not isinstance(row, dict) or set(row) - {"document", "readTime", "done"}:
            raise Unavailable()
        read_time = checked_timestamp(row.get("readTime"))
        if "done" in row and (row["done"] is not True or index != len(rows) - 1):
            raise Unavailable()
        if "document" not in row:
            # An empty results marker or a final completion marker is valid, not a partial row.
            if index != len(rows) - 1:
                raise Unavailable()
            continue
        doc = row["document"]
        if not isinstance(doc, dict) or set(doc) - {"name", "fields", "createTime", "updateTime"}:
            raise Unavailable()
        name = doc.get("name")
        if not isinstance(name, str) or not name.startswith(prefix):
            raise Unavailable()
        suffix = name.removeprefix(prefix)
        if not suffix or "/" in suffix or name in seen:
            raise Unavailable()
        fields = doc.get("fields")
        if not isinstance(fields, dict) or set(fields) != {"status", timestamp_field}:
            raise Unavailable()
        if fields["status"] != {"stringValue": "published"}:
            raise Unavailable()
        timestamp = fields[timestamp_field]
        if not isinstance(timestamp, dict) or set(timestamp) != {"timestampValue"}:
            raise Unavailable()
        timestamp_key = checked_timestamp(timestamp["timestampValue"])
        # A committed first publication cannot occur after the query read itself.
        # Do not reuse this invariant for the legacy createdAt diagnostic count.
        if timestamp_field == "publishedAt" and timestamp_key > read_time:
            raise Unavailable()
        order = (timestamp_key, name)
        if previous is not None and order >= previous:
            raise Unavailable()
        previous = order
        seen.add(name)
        candidates.append((suffix, timestamp["timestampValue"]))
        if len(seen) > LIMIT:
            raise Unavailable()
    return candidates


def count_public_rows(body):
    # The live public read is diagnostic-only; return a count, not draft timestamps.
    return len(_parse_vector_projection(body, "createdAt"))


def expert_candidates(body):
    """Accept only the dated guest contract, never an undocumented legacy field."""
    if len(body) > MAX_BYTES:
        raise Unavailable()
    try:
        response = json.loads(body, object_pairs_hook=unique_object)
    except (UnicodeError, ValueError) as error:
        raise Unavailable() from error
    if not isinstance(response, dict) or set(response) != {"items"}:
        raise Unavailable()
    items = response["items"]
    if not isinstance(items, list) or len(items) > 20:
        raise Unavailable()
    candidates = []
    seen = set()
    for item in items:
        if not isinstance(item, dict) or set(item) != {
            "id", "mime", "sha256", "hotspotX", "hotspotY", "publishedAt",
        }:
            raise Unavailable()
        for key in ("id", "sha256"):
            if not isinstance(item[key], str) or not re.fullmatch(r"[0-9a-f]{64}", item[key]):
                raise Unavailable()
        if item["mime"] not in ("image/png", "image/gif") or item["id"] in seen:
            raise Unavailable()
        if any(type(item[key]) not in (int, float) or not 0 <= item[key] < 1 for key in ("hotspotX", "hotspotY")):
            raise Unavailable()
        checked_timestamp(item["publishedAt"])
        seen.add(item["id"])
        candidates.append((item["id"], item["publishedAt"]))
    return candidates


def check_preview(opener=None):
    # No Firebase ID token, API key, account credential, mutations, retries or cached fallback.
    guest = opener or urllib.request.build_opener(NoRedirect())
    try:
        with guest.open(request(), timeout=TIMEOUT_SECONDS) as response:
            if response.status != 200 or response.headers.get_content_type() != "application/json":
                raise Unavailable()
            return count_public_rows(response.read(MAX_BYTES + 1))
    except (OSError, urllib.error.URLError) as error:
        raise Unavailable() from error


def main():
    try:
        count = check_preview()
    except Unavailable:
        # Never print HTTP response bodies, exception details, document IDs or values.
        print("Preview guest vector projection unavailable; no gallery publication.")
        return 1
    print(f"Preview guest vector projection returned {count} published rows; no gallery publication.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
