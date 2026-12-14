"""Read-only exact Preview vector inventory for an explicitly authorized disposable UID.

Uses local operator ADC; no credentials or proof writes. Reports canonical proofs
for review; does not attest legacy/public namespace or all-writer coverage.
"""
import argparse
from hashlib import sha256
import json
import re
from urllib.parse import quote

PROJECT = "pointify-community-preview"
UID = re.compile(r"[A-Za-z0-9_-]{1,128}")
PREFIX = f"projects/{PROJECT}/databases/(default)/documents"
API = f"https://firestore.googleapis.com/v1/{PREFIX}"
IDENTITY = f"https://identitytoolkit.googleapis.com/v1/projects/{PROJECT}/accounts:lookup"
ALLOWED = {"payload", "stars", "reactions", "comments", "reports"}


def page_all(request, field, *, bound=100):
    out = []
    token = None
    seen = set()
    while True:
        result = request(token)
        page = result.get(field, [])
        if not isinstance(page, list) or len(out) + len(page) > bound:
            raise ValueError(f"Inventory is not bounded: {field}")
        out.extend(page)
        token = result.get("nextPageToken")
        if not token:
            return out
        if not isinstance(token, str) or token in seen:
            raise ValueError("Invalid pagination")
        seen.add(token)


def inspect_vector(request, uid, created_ms, read_time=None):
    if not UID.fullmatch(uid) or type(created_ms) is not int or created_ms <= 0:
        raise ValueError("Require exact disposable UID and generation")
    owner = request("POST", IDENTITY, payload={"localId": [uid]}).get("users", [])
    if len(owner) != 1 or owner[0].get("localId") != uid or owner[0].get("createdAt") != str(created_ms):
        raise ValueError("Auth generation mismatch")
    op = sha256(f"pointify-preview-erasure:{uid}".encode()).hexdigest()
    # Obtain one exact server timestamp, then pin all candidate discovery to it.
    payload = {"documents": [f"{PREFIX}/designs/{uid}_1"], "mask": {"fieldPaths": ["ownerUid", "slot"]}}
    if read_time is not None:
        payload["readTime"] = read_time
    probe = request("POST", API + ":batchGet", payload=payload)
    if len(probe) != 1 or not isinstance(probe[0].get("readTime"), str):
        raise ValueError("No authoritative read time")
    if read_time is not None and probe[0]["readTime"] != read_time:
        raise ValueError("Vector probe changed snapshot")
    read_time = probe[0]["readTime"]
    roots = {f"{PREFIX}/designs/{uid}_{i}": i for i in range(1, 11)}
    owned = request("POST", API + ":runQuery", payload={
        "readTime": read_time,
        "structuredQuery": {
            "select": {"fields": [{"fieldPath": "ownerUid"}, {"fieldPath": "slot"}]},
            "from": [{"collectionId": "designs"}],
            "where": {"fieldFilter": {"field": {"fieldPath": "ownerUid"}, "op": "EQUAL",
                                       "value": {"stringValue": uid}}},
            "limit": 11,
        },
    })
    observed_roots = {}
    for row in owned:
        if row.get("readTime") != read_time:
            raise ValueError("Inconsistent owner-root query")
        if "document" not in row:
            continue
        doc = row["document"]
        name, fields = doc["name"], doc["fields"]
        if name not in roots or name in observed_roots or fields.get("slot", {}).get("stringValue") != str(roots[name]):
            raise ValueError("Noncanonical or duplicate owner root")
        observed_roots[name] = doc.get("updateTime")
    exact = request("POST", API + ":batchGet", payload={
        "documents": list(roots), "readTime": read_time, "mask": {"fieldPaths": ["ownerUid", "slot"]},
    })
    exact_names = set()
    for row in exact:
        name = row.get("missing") or row.get("found", {}).get("name")
        if name not in roots or name in exact_names or row.get("readTime") != read_time:
            raise ValueError("Inconsistent exact root read")
        exact_names.add(name)
        if ("found" in row) != (name in observed_roots):
            raise ValueError("Canonical root exists without exact owner attribution")
    if exact_names != set(roots):
        raise ValueError("Incomplete root read")
    slots = []
    for name, slot in roots.items():
        root_url = API + f"/designs/{quote(uid)}_{slot}"
        cols = page_all(lambda token: request("POST", root_url + ":listCollectionIds", payload={
            "pageSize": 10, "readTime": read_time, **({"pageToken": token} if token else {}),
        }), "collectionIds", bound=5)
        if len(set(cols)) != len(cols) or not set(cols) <= ALLOWED:
            raise ValueError("Unexpected child collection")
        children = []
        for col in cols:
            entries = page_all(lambda token: request("GET", root_url + "/" + col, params={
                "readTime": read_time, "showMissing": "true", "mask.fieldPaths": "schema",
                "pageSize": 5, **({"pageToken": token} if token else {}),
            }), "documents", bound=5)
            expected = name + f"/{col}/" + ("icon" if col == "payload" else uid)
            if any(x.get("name") != expected or not x.get("updateTime") for x in entries) or len(entries) > 1:
                raise ValueError("Peer, unexpected, or partially missing child")
            if entries:
                nested = page_all(lambda token: request("POST", root_url + f"/{col}/" + quote(expected.rsplit("/", 1)[1])
                                  + ":listCollectionIds", payload={"pageSize": 1, "readTime": read_time,
                                  **({"pageToken": token} if token else {})}), "collectionIds", bound=1)
                if nested:
                    raise ValueError("Unexpected further descendants")
                children.append(f"{col}/{expected.rsplit('/', 1)[1]}")
        if children and name not in observed_roots:
            raise ValueError("Orphaned canonical descendants require trusted review")
        evidence = {"readTime": read_time, "rootUpdateTime": observed_roots.get(name), "paths": sorted(children)}
        slots.append({"slot": slot, **evidence})
    return {
        "state": "read_only_canonical_review_not_a_fence",
        "operation": op, "uid": uid, "createdAtMs": created_ms, "readTime": read_time,
        "slots": slots,
        "unverified": ["legacy roots with no authoritative owner field", "public links and caches", "all writers fenced"],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--disposable-uid", required=True)
    parser.add_argument("--generation-ms", required=True, type=int)
    parser.add_argument("--confirm-disposable-read", action="store_true", required=True)
    args = parser.parse_args()
    # Imports are deliberately CLI-only; offline regression uses a fake read transport.
    import google.auth
    from google.auth.transport.requests import AuthorizedSession
    cred, _ = google.auth.default(scopes=["https://www.googleapis.com/auth/cloud-platform"])
    session = AuthorizedSession(cred)

    def request(method, url, *, params=None, payload=None):
        response = session.request(method, url, params=params, json=payload, timeout=12, allow_redirects=False)
        if response.status_code != 200:
            raise RuntimeError(f"Verified read unavailable: HTTP {response.status_code}")
        return response.json()

    print(json.dumps(inspect_vector(request, args.disposable_uid, args.generation_ms), indent=2))


if __name__ == "__main__":
    main()
