"""Offline-only contracts for the owner job census."""
from datetime import datetime, timezone
from hashlib import sha256

from review_disposable_current_jobs import inspect_current_jobs
from review_disposable_vector_census import PREFIX, IDENTITY

UID = "job_fixture"
KEY = sha256(UID.encode()).hexdigest()
JOB = "a" * 64
DAY = "2026-12-13"
TIME = "2026-12-14T19:30:00.000001Z"
GEN = int(datetime(2026, 12, 13, 23, 0, tzinfo=timezone.utc).timestamp()) * 1000
JOB_PATH = f"expertV2TrustedJobs/{KEY}-{JOB}"
REVIEW = f"expertV2PrivateReviews/{KEY}-{JOB}"
QUOTA = f"expertV2QuotaAccount/{DAY}-{KEY}"


def transport(case):
    c = {
        JOB_PATH: {"owner": {"stringValue": KEY}, "status": {"stringValue": "ready"}},
        REVIEW: {"ownerUid": {"stringValue": UID}},
        QUOTA: {"requests": {"integerValue": "1"}},
    }
    if case == "bad_status":
        c[JOB_PATH]["status"] = {"stringValue": "unknown"}
    if case == "orphan":
        c.pop(JOB_PATH)
    if case == "empty":
        c.clear()
    if case == "bad_quota":
        c[QUOTA]["requests"] = {"integerValue": "-1"}

    def document(path):
        return {"name": f"{PREFIX}/{path}", "updateTime": TIME, "fields": c[path]}

    def request(method, url, *, params=None, payload=None):
        assert method == "POST"
        if url == IDENTITY:
            return {"users": [{"localId": UID, "createdAt": payload_generation, "emailVerified": True}]}
        if url.endswith(":batchGet"):
            name = payload["documents"][0]
            path = name[(len(PREFIX) + 1):]
            assert "payload" not in payload.get("mask", {}).get("fieldPaths", [])
            assert "/expertV2QuotaCommunity/" not in url and "expertV2QuotaCommunity/" not in path
            if not path.startswith("expertV2PublicationCounts/"):
                assert payload["readTime"] == TIME
            if path not in c:
                return [{"readTime": TIME, "missing": name}]
            return [{"readTime": TIME, "found": document(path)}]
        if url.endswith(":runQuery"):
            assert payload["readTime"] == TIME
            q = payload["structuredQuery"]
            collection = q["from"][0]["collectionId"]
            assert {"fieldPath": "payload"} not in q["select"]["fields"]
            assert q["limit"] == 11
            if "compositeFilter" in q["where"]:
                bounds = q["where"]["compositeFilter"]["filters"]
                assert bounds[0]["fieldFilter"]["value"]["referenceValue"].endswith(KEY + "-")
                assert bounds[1]["fieldFilter"]["value"]["referenceValue"].endswith(KEY + ".")
                if case == "key_disagreement":
                    return [{"readTime": TIME}]
            return [{"readTime": TIME, "document": document(path)}
                    for path in c if path.startswith(collection + "/")] or [{"readTime": TIME}]
        assert url.endswith(":listCollectionIds") and payload["readTime"] == TIME
        if case == "descendant" and "expertV2PrivateReviews" in url:
            return {"collectionIds": ["unexpected"]}
        return {}
    payload_generation = str(GEN if case != "too_old" else 123)
    return request


ok = inspect_current_jobs(transport("good"), UID, GEN)
assert ok["jobs"] == {JOB: "ready"}
assert set(ok["reviews"]) == {JOB} and set(ok["observedQuotaVersions"]) == {DAY}
assert ok["checkedUtcQuotaDates"] == [DAY, "2026-12-14"] and ok["state"].endswith("not_a_fence")
assert inspect_current_jobs(transport("empty"), UID, GEN)["jobs"] == {}
for case in ("bad_status", "orphan", "bad_quota", "key_disagreement", "descendant", "too_old"):
    try:
        inspect_current_jobs(transport(case), UID, 123 if case == "too_old" else GEN)
    except ValueError:
        continue
    raise AssertionError(case)
print("Eight offline current jobs/private review/quota cases passed")
