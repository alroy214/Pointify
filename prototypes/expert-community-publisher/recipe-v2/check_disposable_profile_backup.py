"""Offline contract tests; never contact Firebase."""
from review_disposable_profile_backup import inspect_profile_backup, IDENTITY, PREFIX

UID = "fixture_profile"
TIME = "2026-12-14T19:00:00.123456Z"
GEN = 123
HANDLE = "fixture"
PROFILE = f"profiles/{UID}"
CLAIM = f"handles/{HANDLE}"
BACKUP = f"pointifyPrivateBackups/{UID}/snapshots/current"


def doc(path, fields):
    return {"name": PREFIX + "/" + path, "updateTime": TIME, "fields": fields}


def standalone(case):
    p = doc(PROFILE, {"handle": {"stringValue": HANDLE}, "displayName": {"stringValue": HANDLE}})
    h = doc(CLAIM, {"uid": {"stringValue": UID}})
    b = doc(BACKUP, {"schema": {"integerValue": "1"}})
    docs = {PROFILE: p, CLAIM: h, BACKUP: b} if case != "absent" else {}
    auth_reads = 0

    def request(method, url, *, params=None, payload=None):
        nonlocal auth_reads
        if url == IDENTITY:
            auth_reads += 1
            generation = "999" if case == "generation_rotates" and auth_reads > 1 else str(GEN)
            return {"users": [{"localId": UID, "createdAt": generation, "emailVerified": True}]}
        if url.endswith(":batchGet"):
            name = payload["documents"][0]
            path = name[len(PREFIX) + 1:]
            if path != PROFILE:
                assert payload["readTime"] == TIME
            snapshot_time = "2026-12-14T19:01:00Z" if path == CLAIM and case == "wrong_snapshot" else TIME
            if path in docs:
                return [{"readTime": snapshot_time, "found": docs[path]}]
            return [{"readTime": snapshot_time, "missing": name}]
        if url.endswith(":runQuery"):
            assert payload["readTime"] == TIME
            assert payload["structuredQuery"]["where"]["fieldFilter"]["value"] == {"stringValue": UID}
            if case == "absent":
                return [{"readTime": TIME}]
            row = {"readTime": TIME, "document": h}
            if case == "alias":
                return [row, {"readTime": TIME, "document": doc("handles/alias", {"uid": {"stringValue": UID}})}]
            if case == "wrong_claim":
                return [{"readTime": TIME, "document": doc(CLAIM, {"uid": {"stringValue": "another_uid"}})}]
            return [row]
        if url.endswith(":listCollectionIds"):
            assert payload["readTime"] == TIME
            if url.endswith(f"/{PROFILE}:listCollectionIds") and case == "descendant":
                return {"collectionIds": ["blocks"]}
            if url.endswith(f"pointifyPrivateBackups/{UID}:listCollectionIds") and case != "absent":
                return {"collectionIds": ["snapshots"]}
            return {}
        assert method == "GET" and url.endswith("/snapshots")
        assert params["readTime"] == TIME and params["mask.fieldPaths"] == "schema"
        if case == "orphan":
            return {"documents": [b, {"name": b["name"].replace("current", "old")}]}
        return {"documents": [b]}

    return request


existing = inspect_profile_backup(standalone("present"), UID, GEN)
assert existing["state"] == "read_only_profile_backup_observation_not_a_fence"
assert existing["handle"] == HANDLE and existing["currentBackupUpdateTime"] == TIME
empty = inspect_profile_backup(standalone("absent"), UID, GEN)
assert empty["handle"] is None and empty["currentBackupUpdateTime"] is None
for case in ("alias", "wrong_claim", "wrong_snapshot", "descendant", "orphan", "generation_rotates"):
    try:
        inspect_profile_backup(standalone(case), UID, GEN)
    except ValueError:
        continue
    raise AssertionError(case)
print("Eight offline profile/handle/backup cases passed")
