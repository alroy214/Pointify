"""Offline same-snapshot curated/social fixture tests."""
from review_disposable_curated_social import inspect_curated_social, PREFIX
from review_disposable_vector_census import IDENTITY

UID = "fixture_social"
TIME = "2026-12-14T19:00:00.123456Z"
GEN = 123
BOARD = "expertPresetBoard/b01"
OWN_SOCIAL = f"designs/peer_2/stars/{UID}"
BLOCK = f"profiles/{UID}/blocks/peer"
SLOT = f"expertRecipeRequests/{UID}/slots/2"
ENT = f"expertPresetEntitlements/{UID}"


def transport(case):
    values = {
        BOARD: {"ownerUid": {"stringValue": UID}, "assetId": {"stringValue": "0" * 64},
                "status": {"stringValue": "published"}, "updatedAt": {"timestampValue": TIME}},
        OWN_SOCIAL: {},
        BLOCK: {},
        SLOT: {"ownerUid": {"stringValue": UID}, "createdAt": {"timestampValue": TIME}},
        ENT: {"enabled": {"booleanValue": True}, "slot": {"stringValue": "b01"}},
    }
    if case == "empty":
        values.clear()
    if case == "wrong_slot_owner":
        values[SLOT]["ownerUid"] = {"stringValue": "peer"}

    def doc(path):
        return {"name": f"{PREFIX}/{path}", "updateTime": TIME, "fields": values[path]}

    def request(method, url, *, params=None, payload=None):
        if url == IDENTITY:
            return {"users": [{"localId": UID, "createdAt": str(GEN), "emailVerified": True}]}
        if url.endswith(":batchGet"):
            path = payload["documents"][0].removeprefix(PREFIX + "/")
            assert not path.endswith("/stars/peer")
            assert "recipe" not in payload["mask"]["fieldPaths"]
            if path != ENT:
                assert payload["readTime"] == TIME
            if path not in values:
                return [{"readTime": TIME, "missing": f"{PREFIX}/{path}"}]
            return [{"readTime": TIME, "found": doc(path)}]
        if url.endswith(":runQuery"):
            assert payload["readTime"] == TIME
            if case == "board_skew":
                return [{"readTime": TIME}]
            return [{"readTime": TIME, "document": doc(BOARD)}] if BOARD in values else [{"readTime": TIME}]
        if url.endswith(":listCollectionIds"):
            path = url.split("/documents/", 1)[1].removesuffix(":listCollectionIds")
            assert payload["readTime"] == TIME
            if case == "orphan" and path == f"designs/peer_2/comments/{UID}":
                return {"collectionIds": ["orphan"]}
            if case == "unexpected_profile_child" and path == f"profiles/{UID}":
                return {"collectionIds": ["hidden_unreviewed"]}
            if path == f"profiles/{UID}" and BLOCK in values:
                return {"collectionIds": ["blocks"]}
            if path == f"expertRecipeRequests/{UID}" and SLOT in values:
                return {"collectionIds": ["slots"]}
            return {}
        assert method == "GET" and params["readTime"] == TIME
        path = url.split("/documents/", 1)[1]
        if path == "designs":
            assert params["mask.fieldPaths"] == ["__pointify_census_no_content__"]
            if case == "over_limit":
                return {"documents": [{"name": f"{PREFIX}/designs/peer{i}_2"} for i in range(21)]}
            return {"documents": [{"name": f"{PREFIX}/designs/peer_2"}]}
        if path.endswith("/blocks"):
            return {"documents": [doc(BLOCK)]}
        if path.endswith("/slots"):
            return {"documents": [doc(SLOT)]}
        raise AssertionError(path)
    return request


actual = inspect_curated_social(transport("good"), UID, GEN)
assert actual["state"].endswith("not_a_fence")
assert actual["boardSlots"] == {"b01": TIME}
assert actual["socialPaths"] == {OWN_SOCIAL: TIME, BLOCK: TIME}
assert actual["recipeSlots"] == {"2": TIME}
assert inspect_curated_social(transport("empty"), UID, GEN)["socialPaths"] == {}
for case in ("over_limit", "orphan", "unexpected_profile_child", "board_skew", "wrong_slot_owner"):
    try:
        inspect_curated_social(transport(case), UID, GEN)
    except ValueError:
        continue
    raise AssertionError(case)
print("Seven offline curated/social/recipe cases passed")

import review_disposable_foundation as bundle

def profile(_request, uid, generation):
    return {"readTime": TIME, "uid": uid, "createdAtMs": generation}

def same_snapshot(_request, uid, generation, read_time):
    assert read_time == TIME
    return {"readTime": read_time, "uid": uid, "createdAtMs": generation, "operation": "same"}

bundle.inspect_profile_backup = profile
bundle.inspect_vector = same_snapshot
bundle.inspect_current_jobs = same_snapshot
bundle.inspect_curated_social = same_snapshot
assert bundle.inspect_disposable_foundation(None, UID, GEN)["state"] == "unsealed_read_only_foundation"

bundle.inspect_current_jobs = lambda *args: {**same_snapshot(*args), "readTime": "different"}
try:
    bundle.inspect_disposable_foundation(None, UID, GEN)
except ValueError:
    pass
else:
    raise AssertionError("Mixed scopes were accepted")
print("Two offline linked-inventory cases passed")
