"""Preview contributor fixture; use only an isolated loopback Firestore emulator."""
import argparse
from hashlib import sha256
import json
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener

PROJECT = "demo-pointify-creator-cards"
DOCS = f"projects/{PROJECT}/databases/(default)/documents"
ALIAS = "1" * 32
UID = "synthetic_creator"
GEN = 1000
STAMP = {"timestampValue": "2025-01-01T00:00:00Z"}
LATER = {"timestampValue": "2025-01-02T00:00:00Z"}
OP = sha256(("pointify-preview-erasure:" + UID).encode()).hexdigest()


def value(raw):
    if isinstance(raw, bool):
        return {"booleanValue": raw}
    if isinstance(raw, int):
        return {"integerValue": str(raw)}
    if isinstance(raw, str):
        return {"stringValue": raw}
    if isinstance(raw, list):
        return {"arrayValue": {"values": [value(entry) for entry in raw]}}
    raise ValueError("Unsupported disposable fixture value")


def exercise(port):
    if not 1 <= port <= 65535:
        raise ValueError("A valid local emulator port is required")
    root = f"http://127.0.0.1:{port}/v1/{DOCS}"
    opener = build_opener(ProxyHandler({}))

    def request(path, *, data=None, admin=False, want=200):
        headers = {"Content-Type": "application/json"}
        if admin:
            headers["Authorization"] = "Bearer owner"  # Emulator only.
        req = Request(root + path, headers=headers, data=None if data is None else json.dumps(data).encode())
        try:
            with opener.open(req, timeout=5) as result:
                assert result.status == want, (path, result.status, want)
                return json.load(result)
        except HTTPError as error:
            assert error.code == want, (path, error.code, want)

    def write(path, fields=None, *, stamp=None, admin=True, want=200):
        name = f"{DOCS}/{path}"
        wire = None if fields is None else {key: value(val) for key, val in fields.items()}
        if stamp is not None:
            wire["publishedAt"] = stamp
        operation = {"delete": name} if wire is None else {"update": {"name": name, "fields": wire}}
        return request(":commit", data={"writes": [operation]}, admin=admin, want=want)

    alias = "publicCreatorCards/" + ALIAS
    binding = "publicCreatorCardBindings/" + ALIAS
    generation = "communityAccountErasureAccountGenerations/" + UID
    profile = "profiles/" + UID
    source = "designs/" + UID + "_1"
    owner_marker = "communityVectorOwnerVisibility/" + UID
    vector_marker = "communityVectorAccountVisibility/" + UID
    handle = "pixel_otter_0420"
    card = {"alias": ALIAS, "name": "@" + handle, "designs": ["Pointer 1"]}
    projected = {"schema": 1, "uid": UID, "generation": GEN, "slot": "1",
                 "vectorMarker": False, "ownerMarker": False}
    design = {"status": "published", "version": 1, "hasImage": False,
              "title": "Pointer 1", "ownerUid": UID, "slot": "1"}

    def check():
        request("/" + alias, want=403)

    for item in (owner_marker, vector_marker, "communityAccountErasureOperations/" + OP,
                 "communityAccountErasureOperations/" + OP.upper(), "communityAccountErasureOwnerFences/" + OP,
                 "communityAccountErasureOwnerFences/" + OP.upper()):
        write(item)
    write("config/community", {"enabled": True, "publicReadEnabled": True})
    write(generation, {"createdAtMs": GEN})
    write(profile, {"handle": handle, "displayName": handle})
    write(binding, projected, stamp=STAMP)
    write(alias, card)
    write(source, design, stamp=STAMP)
    check()
    write("config/community", {"enabled": True, "publicReadEnabled": True, "publicCreatorCardsEnabled": True})
    check()
    request("/" + binding, want=403)
    request("/publicCreatorCards/" + "9" * 32, want=403)
    request("/publicCreatorCards/not-an-alias", want=403)
    request("/publicCreatorCards", want=403)
    request("/publicCreatorCardBindings", want=403)
    write(alias, card, admin=False, want=403)
    write(binding, projected, stamp=STAMP, admin=False, want=403)
    write(alias, {**card, "ownerUid": UID})
    check()
    write(alias, {**card, "designs": ["Pointer 1", "Expert title"]})
    check()
    write(alias, card)
    for marker, key in ((owner_marker, "ownerMarker"), (vector_marker, "vectorMarker")):
        write(marker, {"state": "visible"})
        check()
        write(binding, {**projected, key: True}, stamp=STAMP)
        check()
        write(marker, {"state": "hidden"})
        check()
        write(marker)
        check()
        write(binding, projected, stamp=STAMP)
        check()
    for denied in ("communityAccountErasureOperations/" + OP, "communityAccountErasureOperations/" + OP.upper(),
                   "communityAccountErasureOwnerFences/" + OP, "communityAccountErasureOwnerFences/" + OP.upper()):
        write(denied, {"state": "requested"})
        check()
        write(denied)
        check()
    write(source, {**design, "status": "hidden"}, stamp=STAMP)
    check()
    write(source, design, stamp=LATER)
    check()
    write(source)
    check()
    write(source, design, stamp=STAMP)
    write(profile, {"handle": "pixel_otter_9000", "displayName": "pixel_otter_9000"})
    check()
    write(profile, {"handle": handle, "displayName": handle})
    write(generation, {"createdAtMs": GEN + 1})
    check()
    write(generation)
    check()
    write(generation, {"createdAtMs": GEN})
    check()
    write(binding)
    check()
    write(alias)
    check()
    # Separate, scoped activation in this isolated demo only.
    item_id = "2" * 32
    index = "publicCreatorProfiles/" + ALIAS
    child = index + "/items/" + item_id
    private_index = "publicCreatorIndexBindings/" + ALIAS
    private_child = private_index + "/items/" + item_id
    projected_index = {k: projected[k] for k in
                       ("schema", "uid", "generation", "vectorMarker", "ownerMarker")}
    projected_index["items"] = [item_id]
    index_card = {"alias": ALIAS, "name": "@" + handle, "items": [item_id]}
    item_card = {"id": item_id, "title": "Pointer 1"}
    write(generation, {"createdAtMs": GEN})
    write(profile, {"handle": handle, "displayName": handle})
    write(source, design, stamp=STAMP)
    write(private_index, projected_index)
    write(private_child, projected, stamp=STAMP)
    write(index, index_card)
    write(child, item_card)
    request("/" + index, want=403)
    request("/" + child, want=403)
    write("config/community", {"enabled": True, "publicReadEnabled": True, "publicCreatorSplitEnabled": True})
    assert request("/" + index)["fields"] == {k: value(v) for k, v in index_card.items()}
    assert request("/" + child)["fields"] == {k: value(v) for k, v in item_card.items()}
    for collection in ("publicCreatorProfiles", index + "/items", "publicCreatorIndexBindings",
                       private_index, private_child):
        request("/" + collection, want=403)
    write(index, index_card, admin=False, want=403)
    write(child, item_card, admin=False, want=403)
    write(private_index, projected_index, admin=False, want=403)
    write(private_child, projected, stamp=STAMP, admin=False, want=403)
    request("/" + index + "/items/" + "3" * 32, want=403)
    for denial in ("communityAccountErasureOperations/" + OP, "communityAccountErasureOperations/" + OP.upper(),
                   "communityAccountErasureOwnerFences/" + OP, "communityAccountErasureOwnerFences/" + OP.upper()):
        write(denial, {"state": "requested"})
        request("/" + index, want=403)
        request("/" + child, want=403)
        write(denial)
    for marker in (owner_marker, vector_marker):
        write(marker, {"state": "hidden"})
        request("/" + index, want=403)
        request("/" + child, want=403)
        write(marker)
    write(generation, {"createdAtMs": GEN + 1})
    request("/" + index, want=403)
    request("/" + child, want=403)
    write(generation, {"createdAtMs": GEN})
    write(source, {**design, "status": "hidden"}, stamp=STAMP)
    assert request("/" + index)["fields"] == {k: value(v) for k, v in index_card.items()}
    request("/" + child, want=403)
    write(source)
    request("/" + child, want=403)
    write(source, design, stamp=LATER)
    request("/" + child, want=403)
    write(source, design, stamp=STAMP)
    write(profile, {"handle": "pixel_otter_9000", "displayName": "pixel_otter_9000"})
    request("/" + index, want=403)
    write(profile, {"handle": handle, "displayName": handle})
    write(private_child)
    request("/" + child, want=403)
    write(private_index)
    request("/" + index, want=403)
    # The old one-read contract stays hard-denied even with both flags set.
    request("/" + alias, want=403)
    print("Combined exact split-profile and Vector-item fixture passed.")



if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("port", type=int)
    exercise(parser.parse_args().port)
