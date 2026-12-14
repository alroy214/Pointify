"""Read-only canonical Preview profile/handle and private backup census.

Run only for a fresh, explicitly identified disposable UID. This reports evidence,
not a deletion fence or proof. It does not perform any Firebase writes.
"""
import argparse
import json
import re
from urllib.parse import quote

from review_disposable_vector_census import API, IDENTITY, PREFIX, UID, page_all

PATH_SEGMENT = re.compile(r"[A-Za-z0-9_-]{1,128}")
TIMESTAMP = re.compile(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z")


def verify_generation(request, uid, created_ms):
    response = request("POST", IDENTITY, payload={"localId": [uid]})
    owners = response.get("users")
    if not isinstance(owners, list) or len(owners) != 1:
        raise ValueError("Expected exactly one Auth account")
    owner = owners[0]
    if (
        owner.get("localId") != uid or owner.get("createdAt") != str(created_ms)
        or owner.get("emailVerified") is not True or owner.get("disabled", False) is not False
    ):
        raise ValueError("Expected the verified, enabled disposable Auth generation")


def exact_document(request, path, fields, read_time=None):
    expected = f"{PREFIX}/{path}"
    payload = {"documents": [expected], "mask": {"fieldPaths": fields}}
    if read_time is not None:
        payload["readTime"] = read_time
    rows = request("POST", API + ":batchGet", payload=payload)
    if not isinstance(rows, list) or len(rows) != 1:
        raise ValueError("Expected one exact document observation")
    row = rows[0]
    observed = row.get("readTime")
    if not isinstance(observed, str) or not TIMESTAMP.fullmatch(observed):
        raise ValueError("Missing authoritative read time")
    if read_time is not None and observed != read_time:
        raise ValueError("Snapshot changed")
    if row.get("missing") == expected and "found" not in row:
        return None, observed
    doc = row.get("found")
    if (
        "missing" in row or not isinstance(doc, dict) or doc.get("name") != expected
        or not TIMESTAMP.fullmatch(doc.get("updateTime", ""))
        or not isinstance(doc.get("fields"), dict)
    ):
        raise ValueError("Unexpected exact document response")
    return doc, observed


def exact_children(request, path, read_time, allowed):
    collection_ids = page_all(lambda token: request(
        "POST", API + "/" + path + ":listCollectionIds", payload={
            "readTime": read_time, "pageSize": 10, **({"pageToken": token} if token else {}),
        },
    ), "collectionIds", bound=10)
    if len(set(collection_ids)) != len(collection_ids) or not set(collection_ids) <= allowed:
        raise ValueError("Unexpected child collection; require independent review")
    return set(collection_ids)


def owned_handles(request, uid, read_time):
    rows = request("POST", API + ":runQuery", payload={
        "readTime": read_time,
        "structuredQuery": {
            "from": [{"collectionId": "handles"}],
            "where": {"fieldFilter": {
                "field": {"fieldPath": "uid"}, "op": "EQUAL", "value": {"stringValue": uid},
            }},
            # Two rows are already disqualifying; never truncate a qualifying result.
            "limit": 2,
        },
    })
    if not isinstance(rows, list) or not rows:
        raise ValueError("Missing ownership-query response")
    handles = {}
    for row in rows:
        if row.get("readTime") != read_time or row.get("skippedResults", 0) != 0:
            raise ValueError("Ownership query did not prove the exact snapshot")
        doc = row.get("document")
        if doc is None:
            continue
        name = doc.get("name", "")
        if not name.startswith(PREFIX + "/handles/"):
            raise ValueError("Unexpected collection in handle query")
        handle = name[(len(PREFIX) + len("/handles/")):]
        if (
            not PATH_SEGMENT.fullmatch(handle) or handle in handles
            or doc.get("fields") != {"uid": {"stringValue": uid}}
            or not TIMESTAMP.fullmatch(doc.get("updateTime", ""))
        ):
            raise ValueError("Noncanonical handle ownership")
        handles[handle] = doc
    return handles


def inspect_profile_backup(request, uid, created_ms, read_time=None):
    if not UID.fullmatch(uid) or type(created_ms) is not int or created_ms <= 0:
        raise ValueError("Require exact disposable UID and generation")
    verify_generation(request, uid, created_ms)
    profile_path = "profiles/" + quote(uid)
    profile, read_time = exact_document(request, profile_path, ["handle", "displayName"], read_time)
    handles = owned_handles(request, uid, read_time)
    if len(handles) > 1:
        raise ValueError("Multiple owned handle claims; aliases require review")
    exact_children(request, profile_path, read_time, set())
    handle = None
    handle_version = None
    if profile is None:
        if handles:
            raise ValueError("Orphaned handle claim")
    else:
        v = profile["fields"]
        handle = v.get("handle", {}).get("stringValue")
        if not isinstance(handle, str) or not PATH_SEGMENT.fullmatch(handle):
            raise ValueError("Noncanonical profile handle")
        if v.get("displayName") != {"stringValue": handle} or set(handles) != {handle}:
            raise ValueError("Profile/alias disagreement")
        handle_path = "handles/" + quote(handle)
        claim, _ = exact_document(request, handle_path, ["uid"], read_time)
        if claim is None or claim != handles[handle]:
            raise ValueError("Handle ownership differs from exact claim")
        exact_children(request, handle_path, read_time, set())
        handle_version = claim["updateTime"]
    backup_root = "pointifyPrivateBackups/" + quote(uid)
    # The application only knows snapshots/current. Do not read backup contents.
    base, _ = exact_document(request, backup_root, ["schema"], read_time)
    if base is not None:
        raise ValueError("Unexpected materialized backup parent")
    collections = exact_children(request, backup_root, read_time, {"snapshots"})
    backup_path = backup_root + "/snapshots/current"
    current, _ = exact_document(request, backup_path, ["schema"], read_time)
    if current is not None and current["fields"] != {"schema": {"integerValue": "1"}}:
        raise ValueError("Unsupported backup schema")
    if collections:
        rows = page_all(lambda token: request("GET", API + "/" + backup_root + "/snapshots", params={
            "readTime": read_time, "showMissing": "true", "mask.fieldPaths": "schema",
            "pageSize": 2, **({"pageToken": token} if token else {}),
        }), "documents", bound=2)
        if current is None or rows != [current]:
            raise ValueError("Unexpected or orphaned backup snapshot")
    elif current is not None:
        raise ValueError("Backup discovery and exact read disagree")
    exact_children(request, backup_path, read_time, set())
    verify_generation(request, uid, created_ms)
    return {
        "state": "read_only_profile_backup_observation_not_a_fence",
        "readTime": read_time,
        "uid": uid,
        "createdAtMs": created_ms,
        "profileUpdateTime": profile["updateTime"] if profile else None,
        "handle": handle,
        "handleUpdateTime": handle_version,
        "currentBackupUpdateTime": current["updateTime"] if current else None,
        "unverified": [
            "historical data without authoritative ownership",
            "other product paths and public readers",
            "all native and privileged writers fenced",
        ],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--disposable-uid", required=True)
    parser.add_argument("--generation-ms", type=int, required=True)
    parser.add_argument("--confirm-disposable-read", action="store_true", required=True)
    args = parser.parse_args()

    import google.auth
    from google.auth.transport.requests import AuthorizedSession

    cred, _ = google.auth.default(scopes=["https://www.googleapis.com/auth/cloud-platform"])
    session = AuthorizedSession(cred)

    def request(method, url, *, params=None, payload=None):
        response = session.request(method, url, params=params, json=payload, timeout=12, allow_redirects=False)
        if response.status_code != 200:
            raise RuntimeError(f"Verified read unavailable: HTTP {response.status_code}")
        return response.json()

    print(json.dumps(inspect_profile_backup(request, args.disposable_uid, args.generation_ms), indent=2))


if __name__ == "__main__":
    main()
