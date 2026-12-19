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

    def check(want=200):
        result = request("/" + alias, want=want)
        if want == 200:
            assert result["name"] == f"{DOCS}/{alias}"
            assert result["fields"] == {key: value(val) for key, val in card.items()}

    for item in (owner_marker, vector_marker, "communityAccountErasureOperations/" + OP,
                 "communityAccountErasureOperations/" + OP.upper(), "communityAccountErasureOwnerFences/" + OP):
        write(item)
    write("config/community", {"enabled": True, "publicReadEnabled": True})
    write(generation, {"createdAtMs": GEN})
    write(profile, {"handle": handle, "displayName": handle})
    write(binding, projected, stamp=STAMP)
    write(alias, card)
    write(source, design, stamp=STAMP)
    check(403)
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
    check(403)
    write(alias, {**card, "designs": ["Pointer 1", "Expert title"]})
    check(403)
    write(alias, card)
    for marker, key in ((owner_marker, "ownerMarker"), (vector_marker, "vectorMarker")):
        write(marker, {"state": "visible"})
        check(403)
        write(binding, {**projected, key: True}, stamp=STAMP)
        check()
        write(marker, {"state": "hidden"})
        check(403)
        write(marker)
        check(403)
        write(binding, projected, stamp=STAMP)
        check()
    for denied in ("communityAccountErasureOperations/" + OP, "communityAccountErasureOperations/" + OP.upper(),
                   "communityAccountErasureOwnerFences/" + OP):
        write(denied, {"state": "requested"})
        check(403)
        write(denied)
        check()
    write(source, {**design, "status": "hidden"}, stamp=STAMP)
    check(403)
    write(source, design, stamp=LATER)
    check(403)
    write(source)
    check(403)
    write(source, design, stamp=STAMP)
    write(profile, {"handle": "pixel_otter_9000", "displayName": "pixel_otter_9000"})
    check(403)
    write(profile, {"handle": handle, "displayName": handle})
    write(generation, {"createdAtMs": GEN + 1})
    check(403)
    write(generation)
    check(403)
    write(generation, {"createdAtMs": GEN})
    check()
    write(binding)
    check(403)
    write(alias)
    check(403)
    print("Preview creator card exact GET, generation and retirement matrix passed.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("port", type=int)
    exercise(parser.parse_args().port)
