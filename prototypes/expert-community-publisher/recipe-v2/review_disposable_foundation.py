"""Assemble one Preview owner inventory from one snapshot, without writing a proof.

This is a read-only preflight for the narrow disposable cohort. It intentionally
rejects unsupported namespaces. In particular, profile evidence requires no
descendants: an owner with blocks needs reviewed leaves cleared before the
canonical profile proof can be evaluated on a fresh snapshot.
"""
import argparse
import json

from review_disposable_curated_social import inspect_curated_social
from review_disposable_current_jobs import inspect_current_jobs
from review_disposable_profile_backup import inspect_profile_backup
from review_disposable_vector_census import inspect_vector


def inspect_disposable_foundation(request, uid, created_ms):
    profile = inspect_profile_backup(request, uid, created_ms)
    read_time = profile["readTime"]
    vector = inspect_vector(request, uid, created_ms, read_time)
    jobs = inspect_current_jobs(request, uid, created_ms, read_time)
    social = inspect_curated_social(request, uid, created_ms, read_time)
    for inventory in (vector, jobs, social):
        if (inventory["readTime"], inventory["uid"], inventory["createdAtMs"]) != (read_time, uid, created_ms):
            raise ValueError("Linked scope refused the exact generation or snapshot")
    if len({inventory["operation"] for inventory in (vector, jobs, social)}) != 1:
        raise ValueError("Linked scope refused the exact operation")
    return {
        "state": "unsealed_read_only_foundation",
        "readTime": read_time, "uid": uid, "createdAtMs": created_ms,
        "profileAndPrivateBackup": profile,
        "canonicalVectors": vector,
        "jobsAndQuota": jobs,
        "curatedSocialAndRecipeSlots": social,
        "unverified": [
            "operator identity authorization is not attested by this output",
            "public/direct links and cache closure",
            "unattributed historical records and complete owner key history",
            "authoritative writer closure and consent",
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
    from review_disposable_vector_census import API, IDENTITY

    credential, _ = google.auth.default(scopes=["https://www.googleapis.com/auth/cloud-platform"])
    session = AuthorizedSession(credential)

    def read(method, url, *, params=None, payload=None):
        is_document_query = method == "POST" and url in {API + ":batchGet", API + ":runQuery"}
        is_collection_query = method == "POST" and url.startswith(API + "/") and url.endswith(":listCollectionIds")
        is_document_list = method == "GET" and url.startswith(API + "/")
        if not (is_document_query or is_collection_query or is_document_list or (method, url) == ("POST", IDENTITY)):
            raise ValueError("Only exact read operations are allowed")
        response = session.request(method, url, params=params, json=payload, timeout=12, allow_redirects=False)
        if response.status_code != 200:
            raise RuntimeError(f"Verified read unavailable: HTTP {response.status_code}")
        return response.json()

    print(json.dumps(inspect_disposable_foundation(read, args.disposable_uid, args.generation_ms), indent=2))


if __name__ == "__main__":
    main()
