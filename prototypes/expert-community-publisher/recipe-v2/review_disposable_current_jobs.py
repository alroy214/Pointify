"""Read-only v2 job, private review, and UTC account quota census for one disposable Preview owner.

Never reads private review media or a shared quota document. It does not prove
writer closure, UID non-reuse, older quotas, or permission to write a seal.
"""
from datetime import datetime, timedelta, timezone
from hashlib import sha256
import re

from review_disposable_profile_backup import TIMESTAMP, exact_children, exact_document, verify_generation
from review_disposable_vector_census import API, PREFIX, UID

HEX = re.compile(r"[a-f0-9]{64}")
UNSIGNED = re.compile(r"(?:0|[1-9][0-9]*)")
STATES = {"queued", "claimed", "ready", "published", "erasing"}


def query_rows(request, collection, filters, fields, read_time):
    clauses = [{"fieldFilter": {"field": {"fieldPath": key}, "op": op, "value": value}}
               for key, op, value in filters]
    where = clauses[0] if len(clauses) == 1 else {"compositeFilter": {"op": "AND", "filters": clauses}}
    rows = request("POST", API + ":runQuery", payload={
        "readTime": read_time,
        "structuredQuery": {
            "from": [{"collectionId": collection}],
            "where": where,
            "select": {"fields": [{"fieldPath": field} for field in fields]},
            "limit": 11,
        },
    })
    if not isinstance(rows, list) or not rows:
        raise ValueError("Missing exact job discovery response")
    found = {}
    parent = f"{PREFIX}/{collection}/"
    for row in rows:
        if row.get("readTime") != read_time or row.get("skippedResults", 0) != 0:
            raise ValueError("Job discovery did not prove the same snapshot")
        doc = row.get("document")
        if doc is None:
            continue
        name = doc.get("name", "")
        if (
            not name.startswith(parent) or name in found
            or not TIMESTAMP.fullmatch(doc.get("updateTime", ""))
            or not isinstance(doc.get("fields"), dict)
        ):
            raise ValueError("Unexpected or duplicate row in job discovery")
        found[name] = doc
    if len(found) > 10:
        raise ValueError("Job inventory exceeds the deletion-stage bound")
    return found


def owner_collection(request, collection, owner_field, owner, key, fields, read_time):
    # Two independent index views: owner attribution and the physical keyspace.
    # Querying the owner field alone misses a corrupted or misattributed owner-key row.
    rows = query_rows(request, collection, [(owner_field, "EQUAL", {"stringValue": owner})], fields, read_time)
    stem = f"{PREFIX}/{collection}/{key}"
    names = query_rows(request, collection, [
        ("__name__", "GREATER_THAN_OR_EQUAL", {"referenceValue": stem + "-"}),
        ("__name__", "LESS_THAN", {"referenceValue": stem + "."}),
    ], fields, read_time)
    if rows != names:
        raise ValueError(f"Ownership and keyspace disagree: {collection}")
    result = {}
    for name, row in rows.items():
        suffix = name.removeprefix(stem + "-")
        if not HEX.fullmatch(suffix) or row["fields"].get(owner_field) != {"stringValue": owner}:
            raise ValueError(f"Unrecognized owner {collection} key")
        path = f"{collection}/{key}-{suffix}"
        exact, _ = exact_document(request, path, fields, read_time)
        if exact != row:
            raise ValueError("Exact job or review observation differs from discovery")
        exact_children(request, path, read_time, set())
        result[suffix] = row
    return result


def inspect_current_jobs(request, uid, created_ms, read_time=None):
    if not UID.fullmatch(uid) or type(created_ms) is not int or created_ms <= 0:
        raise ValueError("Require exact disposable UID and generation")
    verify_generation(request, uid, created_ms)
    key = sha256(uid.encode("ascii")).hexdigest()
    operation = sha256(f"pointify-preview-erasure:{uid}".encode("ascii")).hexdigest()
    _, read_time = exact_document(request, f"expertV2PublicationCounts/{key}", ["active"], read_time)
    first = datetime.fromtimestamp(created_ms // 1000, tz=timezone.utc).date()
    snapshot = datetime.fromisoformat(read_time.replace("Z", "+00:00"))
    midnight_count = (snapshot.date() - first).days
    if snapshot < datetime.fromtimestamp(created_ms / 1000, tz=timezone.utc) or not 0 <= midnight_count < 10:
        raise ValueError("Only a fresh generation spanning at most ten UTC quota dates can be inventoried")
    jobs = owner_collection(request, "expertV2TrustedJobs", "owner", key, key,
                            ["owner", "status", "erasureOperation", "erasurePriorStatus"], read_time)
    reviews = owner_collection(request, "expertV2PrivateReviews", "ownerUid", uid, key,
                               ["ownerUid"], read_time)
    if set(reviews) - set(jobs):
        raise ValueError("Orphaned private review; require trusted reconciliation")
    statuses = {}
    for job, row in jobs.items():
        fields = row["fields"]
        state = fields.get("status", {}).get("stringValue")
        if state not in STATES:
            raise ValueError("Unsupported trusted job state")
        if state == "erasing":
            if (
                fields.get("erasureOperation", {}).get("stringValue") != operation
                or fields.get("erasurePriorStatus", {}).get("stringValue") not in STATES - {"erasing"}
            ):
                raise ValueError("Job belongs to a different or malformed erasure operation")
        statuses[job] = state
    quota = {}
    checked_days = []
    for i in range(midnight_count + 1):
        day = (first + timedelta(days=i)).isoformat()
        path = f"expertV2QuotaAccount/{day}-{key}"
        counter, _ = exact_document(request, path, ["requests"], read_time)
        exact_children(request, path, read_time, set())
        if counter is not None:
            value = counter["fields"].get("requests", {}).get("integerValue")
            if not isinstance(value, str) or not UNSIGNED.fullmatch(value) or len(value) > 19:
                raise ValueError("Malformed account quota count")
            quota[day] = counter["updateTime"]
        checked_days.append(day)
    verify_generation(request, uid, created_ms)
    return {
        "state": "read_only_current_jobs_observation_not_a_fence",
        "uid": uid,
        "createdAtMs": created_ms,
        "operation": operation,
        "readTime": read_time,
        "jobs": statuses,
        "reviews": {job: row["updateTime"] for job, row in reviews.items()},
        "observedQuotaVersions": quota,
        "checkedUtcQuotaDates": checked_days,
        "unverified": [
            "UID history and quota rows predating the observed Auth generation",
            "legacy namespaces and unrelated data lacking attribution",
            "all privileged writers fenced",
        ],
    }


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--disposable-uid", required=True)
    parser.add_argument("--generation-ms", type=int, required=True)
    parser.add_argument("--confirm-disposable-read", action="store_true", required=True)
    args = parser.parse_args()
    import google.auth
    from google.auth.transport.requests import AuthorizedSession
    import json
    cred, _ = google.auth.default(scopes=["https://www.googleapis.com/auth/cloud-platform"])
    session = AuthorizedSession(cred)

    def request(method, url, *, params=None, payload=None):
        response = session.request(method, url, params=params, json=payload, timeout=12, allow_redirects=False)
        if response.status_code != 200:
            raise RuntimeError(f"Verified read unavailable: HTTP {response.status_code}")
        return response.json()

    print(json.dumps(inspect_current_jobs(request, args.disposable_uid, args.generation_ms), indent=2))
