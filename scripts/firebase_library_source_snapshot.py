"""Default-off exact-name scan for review of the two Firebase catalog sources.

A complete scan proves enumeration, not owner eligibility, trusted dates,
stored asset digests, or a grant to render/publish. Do not expose these rows.
"""
from concurrent.futures import ThreadPoolExecutor, wait
from contextvars import ContextVar, copy_context
from dataclasses import dataclass
from time import monotonic

from firebase_gallery_catalog import ID, Unavailable, timestamp
from firebase_gallery_projection import VECTOR_ID
from firestore_server import Firestore, FirestoreError, Timestamp, decode_fields, gallery_read_deadline

PREFIX = "projects/pointify-community-preview/databases/(default)/documents"
COLLECTIONS = {
    "designs": (VECTOR_ID, ("status", "ownerUid", "publishedAt", "hasImage", "version", "pointer", "title")),
    "expertV2PublicMedia": (ID, ("status", "ownerKey", "publishedAt", "mime", "hotspotX", "hotspotY",
                                "publicationVisibility")),
}
PAGE_SIZE = 32
PAGE_LIMIT = 16  # Per collection; includes the required terminal empty request.
SECONDS = 45


@dataclass(frozen=True, repr=False)
class PrivateCatalogRow:
    name: str
    version: str
    created_at: str | None
    published_at: str | None
    fields: dict


@dataclass(frozen=True, repr=False)
class PrivateSourceScan:
    regular: tuple
    expert: tuple


def _transaction(value):
    return (type(value) is str and 1 <= len(value) <= 2048
            and value.isascii() and all(c.isalnum() or c in "+/_-=" for c in value))


def _name(collection, value):
    if type(value) is not str or collection not in COLLECTIONS:
        return False
    root = f"{PREFIX}/{collection}/"
    return value.startswith(root) and COLLECTIONS[collection][0].fullmatch(value[len(root):]) is not None


def _query(collection, after=None):
    query = {
        "from": [{"collectionId": collection}],
        "select": {"fields": [{"fieldPath": field} for field in COLLECTIONS[collection][1]]},
        "where": {"fieldFilter": {"field": {"fieldPath": "status"}, "op": "EQUAL",
                                   "value": {"stringValue": "published"}}},
        "orderBy": [{"field": {"fieldPath": "__name__"}, "direction": "ASCENDING"}],
        "limit": PAGE_SIZE,
    }
    if after is not None:
        query["startAt"] = {"values": [{"referenceValue": after}], "before": False}
    return query


def allows_library_query(body):
    """Separate exact allowlist; the ordinary gallery query path is unchanged."""
    if type(body) is not dict or body.keys() != {"transaction", "structuredQuery"}:
        return False
    if not _transaction(body["transaction"]) or type(body["structuredQuery"]) is not dict:
        return False
    query = body["structuredQuery"]
    for collection in COLLECTIONS:
        base = _query(collection)
        if query == base and type(query.get("limit")) is int:
            return True
        cursor = query.get("startAt")
        if type(cursor) is not dict or cursor.get("before") is not False:
            continue
        values = cursor.get("values")
        if type(values) is not list or len(values) != 1 or type(values[0]) is not dict:
            continue
        after = values[0].get("referenceValue")
        if _name(collection, after) and query == _query(collection, after) and type(query.get("limit")) is int:
            return True
    return False


def _page(reply, collection, after):
    if type(reply) is not list or not 1 <= len(reply) <= PAGE_SIZE + 1:
        raise Unavailable()
    rows = []
    for i, row in enumerate(reply):
        if (type(row) is not dict or not row.keys() <= {"document", "readTime", "done", "skippedResults"}
                or "readTime" not in row
                or ("done" in row and (row["done"] is not True or i != len(reply) - 1))
                or ("skippedResults" in row and (type(row["skippedResults"]) is not int or row["skippedResults"] != 0))):
            raise Unavailable()
        timestamp(row["readTime"])
        if "document" not in row:
            if i != len(reply) - 1:
                raise Unavailable()
            continue
        doc = row["document"]
        if (type(doc) is not dict or not {"name", "fields", "updateTime"} <= doc.keys()
                or not doc.keys() <= {"name", "fields", "updateTime", "createTime"}
                or not _name(collection, doc["name"])
                or (after is not None and doc["name"] <= after)
                or type(doc["fields"]) is not dict or not doc["fields"].keys() <= set(COLLECTIONS[collection][1])):
            raise Unavailable()
        timestamp(doc["updateTime"])
        if "createTime" in doc:
            timestamp(doc["createTime"])
        raw_fields = doc["fields"]
        if (any(type(value) is not dict or len(value) != 1 for value in raw_fields.values())
                or raw_fields.get("status") != {"stringValue": "published"}):
            raise Unavailable()
        fields = decode_fields(raw_fields)
        if fields.get("status") != "published":
            raise Unavailable()
        published = fields.get("publishedAt")
        if "publishedAt" in fields:
            if type(published) is not Timestamp:
                raise Unavailable()
            timestamp(published.value)
        after = doc["name"]
        rows.append(PrivateCatalogRow(after, doc["updateTime"], doc.get("createTime"),
                                      published.value if published else None, fields))
    if len(rows) > PAGE_SIZE:
        raise Unavailable()
    return rows


def _scan(db, tx, collection, check):
    after = None
    rows = []
    for _ in range(PAGE_LIMIT):
        check()
        result = db.request("POST", ":runQuery", {"transaction": tx, "structuredQuery": _query(collection, after)})
        check()
        page = _page(result, collection, after)
        if not page:
            # Explicit successful empty response at the next exclusive bound.
            # Short nonempty pages never establish collection exhaustion.
            return tuple(rows)
        after = page[-1].name
        rows.extend(page)
    raise Unavailable()


# The live catalog transport is the exact read-only Firestore adapter. Do not
# parallelize other transports, write paths, dependent pages, or nested waves.
_CATALOG_WAVE_ACTIVE = ContextVar("pointify_catalog_wave_active", default=False)


def _catalog_wave_width(db):
    return 2 if (type(db) is Firestore and (db.catalog_snapshot is True
                 or (db.creator_guest_alias is not None and db.creator_guest_owner is not None
                     and db.catalog_read_time is True))
                 and type(gallery_read_deadline()) in (int, float)
                 and type(db.read_deadline) in (int, float) and db.prefix == PREFIX) else 1


def _catalog_read_wave(db, tx, check, jobs, *, on_failure=None):
    """Run at most two already-admitted independent reads; join before returning."""
    if (type(jobs) is not tuple or not 1 <= len(jobs) <= 2
            or not all(map(callable, jobs)) or not _transaction(tx)
            or _CATALOG_WAVE_ACTIVE.get()):
        raise Unavailable()
    ambient = gallery_read_deadline()
    transport_deadline = getattr(db, "read_deadline", None)
    catalog = _catalog_wave_width(db) == 2

    def guard():
        if catalog:
            if (gallery_read_deadline() != ambient or db.read_deadline != transport_deadline
                    or _catalog_wave_width(db) != 2 or db.prefix != PREFIX):
                raise Unavailable()
            if monotonic() >= min(ambient, transport_deadline):
                raise FirestoreError("DEADLINE_EXCEEDED", deadline_origin="local-budget")
        check()

    def run(job):
        token = _CATALOG_WAVE_ACTIVE.set(True)
        try:
            guard()
            result = job(db, tx, guard)
            guard()
            return result
        finally:
            _CATALOG_WAVE_ACTIVE.reset(token)

    def resolve(index, operation):
        try:
            return operation()
        except BaseException as error:
            if on_failure is not None:
                try:
                    on_failure(index)
                except Exception:
                    pass
            # Firestore.transact normally retries ABORTED. This already
            # dispatched authoritative catalog wave must fail, not replay.
            if catalog and isinstance(error, FirestoreError) and error.code == "ABORTED":
                raise Unavailable() from None
            raise

    guard()
    if not catalog or len(jobs) == 1:
        return tuple(resolve(i, lambda job=job: run(job)) for i, job in enumerate(jobs))
    # Separate copied contexts retain exactly the caller's absolute deadline.
    # No new pair is submitted before both threads finish. Context manager
    # also joins any started peer if submission itself fails. The existing
    # adapter enforces each request's timeout, response cap and scope.
    with ThreadPoolExecutor(max_workers=2, thread_name_prefix="pointify-catalog-wave") as pool:
        futures = tuple(pool.submit(copy_context().run, run, job) for job in jobs)
        wait(futures)
        result = tuple(resolve(i, future.result) for i, future in enumerate(futures))
    guard()
    return result


def _scan_catalog_sources(db, tx, check, *, include_regular=True, note=None):
    collections = tuple(COLLECTIONS) if include_regular else ("expertV2PublicMedia",)
    phase = lambda index: "regular-scan" if collections[index] == "designs" else "expert-scan"
    if note is not None:
        note(phase(0))
    jobs = tuple(lambda database, transaction, guard, collection=collection:
                 _scan(database, transaction, collection, guard) for collection in collections)
    results = _catalog_read_wave(db, tx, check, jobs,
                                 on_failure=(lambda i: note(phase(i))) if note is not None else None)
    if note is not None:
        note(phase(len(collections) - 1))
    return tuple(zip(collections, results, strict=True))


def review_library_source_snapshot(db, *, enabled=False, clock=monotonic):
    """Return private candidates only after both scans end within one transaction."""
    if enabled is not True or db.prefix != PREFIX:
        raise Unavailable()
    deadline = clock() + SECONDS

    def check():
        if clock() >= deadline:
            raise Unavailable()

    def read(tx):
        if not _transaction(tx):
            raise Unavailable()
        regular = _scan(db, tx, "designs", check)
        expert = _scan(db, tx, "expertV2PublicMedia", check)
        return PrivateSourceScan(regular, expert), []

    try:
        result = db.transact(read, read_only=True)
        check()
        return result
    except (FirestoreError, AttributeError, KeyError, OSError, StopIteration, TypeError, ValueError):
        raise Unavailable() from None
