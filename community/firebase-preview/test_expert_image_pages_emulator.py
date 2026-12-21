"""Exercise exact page get-only rules against the disposable loopback emulator."""
from http.client import HTTPConnection
import json
import os

PROJECT = "demo-pointify-expert-image-pages"
ROOT = f"/v1/projects/{PROJECT}/databases/(default)/documents"
REV = "a" * 64
NEXT = "b" * 32


def value(data):
    if data is None:
        return {"nullValue": None}
    if isinstance(data, bool):
        return {"booleanValue": data}
    if isinstance(data, int):
        return {"integerValue": str(data)}
    if isinstance(data, str):
        return {"stringValue": data}
    if isinstance(data, list):
        return {"arrayValue": {"values": [value(item) for item in data]}}
    if isinstance(data, dict):
        return {"mapValue": {"fields": {key: value(item) for key, item in data.items()}}}
    raise ValueError("Invalid fixture")


def request(method, path, status, data=None, *, owner=False):
    assert os.environ.get("FIRESTORE_EMULATOR_HOST") == "127.0.0.1:8088"
    conn = HTTPConnection("127.0.0.1", 8088, timeout=5)
    headers = {"Content-Type": "application/json"}
    if owner:
        headers["Authorization"] = "Bearer owner"  # Emulator admin fixture, never a real credential.
    body = json.dumps({"fields": {key: value(item) for key, item in data.items()}}) if data else None
    try:
        conn.request(method, ROOT + "/" + path, body=body, headers=headers)
        response = conn.getresponse()
        response.read()
        assert response.status == status, (method, path, response.status, status)
    finally:
        conn.close()


def page(key, data, *, revision=REV):
    request("PATCH", f"communityGalleryImagePages/{key}", 200, data, owner=True)
    request("PATCH", f"communityGalleryImagePageReceipts/{key}", 200,
            {"revision": revision, "page": data}, owner=True)


def run():
    request("PATCH", "config/community", 200,
            {"enabled": True, "publicReadEnabled": True}, owner=True)
    latest = {"schema": 1, "ids": [f"{i:064x}" for i in range(25)], "next": NEXT}
    older = {"schema": 1, "ids": ["e"*64], "next": None}
    page("latest", latest)
    page(NEXT, older)
    request("GET", "communityGalleryImagePages/latest", 403)
    request("PATCH", "config/communityGallery", 200,
            {"enabled": True, "expertImagePageRevision": REV}, owner=True)
    request("GET", "communityGalleryImagePages/latest", 200)
    request("GET", f"communityGalleryImagePages/{NEXT}", 200)
    request("GET", "communityGalleryImagePages", 403)
    request("GET", "communityGalleryImagePageReceipts/latest", 403)
    request("PATCH", "communityGalleryImagePages/latest", 403, latest)
    request("DELETE", f"communityGalleryImagePages/{NEXT}", 403)
    request("PATCH", "communityGalleryImagePageReceipts/latest", 403, {"revision": REV})
    page(NEXT, older, revision="f"*64)
    request("GET", f"communityGalleryImagePages/{NEXT}", 403)
    request("GET", "communityGalleryImagePages/latest", 403)
    page(NEXT, older)
    for bad in (latest | {"private": True}, latest | {"ids": ["f"*64]*25},
                latest | {"ids": [str(i) for i in range(25)]},
                latest | {"ids": latest["ids"][:3]}):
        page("latest", bad)
        request("GET", "communityGalleryImagePages/latest", 403)
    page("latest", {"schema": 1, "ids": [], "next": None})
    request("GET", "communityGalleryImagePages/latest", 200)


if __name__ == "__main__":
    run()
