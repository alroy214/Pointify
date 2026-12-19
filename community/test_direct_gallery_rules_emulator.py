"""Read-only guest visibility contract; seed only a disposable loopback emulator."""
import argparse
from hashlib import sha256
import json
from urllib.error import HTTPError
from urllib.request import Request, build_opener, ProxyHandler

from test_vector_publication_rules_emulator import value

PROJECT = "demo-pointify-gallery"
DATABASE = f"projects/{PROJECT}/databases/(default)/documents"
STAMP = {"timestampValue": "2026-01-01T00:00:00Z"}
VECTOR, EXPERT, MEDIA = "a" * 64, "b" * 64, "c" * 64
UID = "local_gallery_fixture"
KEY = sha256(UID.encode()).hexdigest()
OPERATION = sha256(("pointify-preview-erasure:" + UID).encode()).hexdigest()


def exercise(port):
    if not 1 <= port <= 65535:
        raise ValueError("local port required")
    root = f"http://127.0.0.1:{port}/v1/{DATABASE}"
    opener = build_opener(ProxyHandler({}))

    def request(path, *, payload=None, admin=False, want=200):
        headers = {"Content-Type": "application/json"}
        if admin:
            headers["Authorization"] = "Bearer owner"  # Local emulator only.
        req = Request(root + path, headers=headers,
                      data=None if payload is None else json.dumps(payload).encode())
        try:
            with opener.open(req, timeout=5) as result:
                assert result.status == want, (path, result.status, want)
                return json.load(result)
        except HTTPError as error:
            assert error.code == want, (path, error.code, want, error.read().decode())

    def write(path, *, data=None, published_at=False, admin=True, want=200, raw=None):
        name = f"{DATABASE}/{path}"
        fields = {k: value(v) for k, v in data.items()} if data is not None else None
        if published_at:
            fields["publishedAt"] = STAMP
        if raw:
            fields.update(raw)
        change = {"delete": name} if fields is None else {"update": {"name": name, "fields": fields}}
        request(":commit", payload={"writes": [change]}, admin=admin, want=want)

    names = {VECTOR: "communityGalleryEntries/" + VECTOR, EXPERT: "communityGalleryEntries/" + EXPERT}
    index = "communityGalleryCandidates/latest"
    vector = "designs/" + UID + "_1"
    expert = "expertV2PublicMedia/" + MEDIA
    binding = "communityGalleryBindings/"
    write("config/community", data={"enabled": True, "publicReadEnabled": True})
    write("config/communityGallery", data={"enabled": True})
    write("config/expertRecipeQueue", data={"enabled": True})
    write(index, data={"schema": 1}, raw={"ids": {"arrayValue": {"values": [
        {"stringValue": VECTOR}, {"stringValue": EXPERT}]}}})
    fixture_vector = {"ownerUid": UID, "version": 1, "hasImage": False, "status": "published"}
    fixture_expert = {"ownerKey": KEY, "status": "published", "mime": "image/png",
                      "hotspotX": .1, "hotspotY": .1}
    write(vector, data=fixture_vector, published_at=True)
    write(expert, data=fixture_expert, published_at=True)
    def bind(vector=False, owner=False, expert_marker=False):
        write(binding + VECTOR, data={"kind": "vector", "sourceId": UID + "_1",
              "visibility": {"vector": vector, "owner": owner}}, published_at=True)
        write(binding + EXPERT, data={"kind": "expert", "sourceId": MEDIA, "ownerUid": UID,
              "visibility": {"vector": vector, "owner": owner, "expert": expert_marker}}, published_at=True)
    bind()
    for ident, kind in ((VECTOR, "vector"), (EXPERT, "expert")):
        write(names[ident], data={"kind": kind}, published_at=True)
        assert set(request("/" + names[ident])["fields"]) == {"kind", "publishedAt"}
        request("/" + binding + ident, want=403)
        write(names[ident], data={"kind": kind}, published_at=True, admin=False, want=403)
    assert set(request("/" + index)["fields"]) == {"schema", "ids"}
    for c, subject in (("communityVectorAccountVisibility", UID), ("communityVectorOwnerVisibility", UID), ("communityAccountVisibility", KEY)):
        write(c + "/" + subject, data={"state": "visible"})
    for entry in names.values():
        request("/" + entry, want=403)
    bind(True, True, True)
    for entry in names.values():
        request("/" + entry)
    owned = "communityVectorOwnerVisibility/" + UID
    write(owned, data={"state": "hidden"})
    for entry in names.values():
        request("/" + entry, want=403)
    write(owned, data={"state": "visible"})
    for collection in ("communityGalleryEntries", "communityGalleryCandidates", "communityGalleryBindings"):
        request("/" + collection, want=403)
    write(vector, data={**fixture_vector, "status": "hidden"}, published_at=True)
    request("/" + names[VECTOR], want=403)
    request("/" + names[EXPERT])
    write(vector, data=fixture_vector, published_at=True)
    # Individual Expert visibility is independent of account and legacy publication status.
    for marker in ("hidden", "unknown", None):
        write(expert, data={**fixture_expert, "publicationVisibility": marker}, published_at=True)
        request("/" + names[EXPERT], want=403)
        request("/" + names[VECTOR])
    write(expert, data={**fixture_expert, "publicationVisibility": "visible"}, published_at=True)
    request("/" + names[EXPERT])
    write("communityAccountVisibility/" + KEY, data={"state": "hidden"})
    request("/" + names[EXPERT], want=403)
    request("/" + names[VECTOR])
    write("communityAccountVisibility/" + KEY)
    request("/" + names[EXPERT], want=403)
    bind(True, True, False)
    request("/" + names[EXPERT])
    for key in (OPERATION, OPERATION.upper()):
        operation = "communityAccountErasureOperations/" + key
        write(operation, data={"state": "requested"})
        for source in (names[VECTOR], names[EXPERT]):
            request("/" + source, want=403)
        write(operation)
    write(vector)
    write(expert)
    for source in (names[VECTOR], names[EXPERT]):
        request("/" + source, want=403)
    write("config/communityGallery", data={"enabled": False})
    request("/" + index, want=403)
    print("Direct Firebase guest exact-GET, hiding, erasure and deletion passed.")




if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("port", type=int)
    exercise(cli.parse_args().port)
