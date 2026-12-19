"""Exercise the composed rules in an isolated local Firestore, never a live project."""
import argparse
from base64 import urlsafe_b64encode
import json
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen

PROJECT = "demo-vector-clock"
DATABASE = f"projects/{PROJECT}/databases/(default)/documents"


def token(uid):
    def encode(data):
        return urlsafe_b64encode(json.dumps(data).encode()).decode().rstrip("=")
    now = int(time.time())
    return encode({"alg": "none", "typ": "JWT"}) + "." + encode({
        "sub": uid, "user_id": uid, "email_verified": True,
        "aud": PROJECT, "iss": f"https://securetoken.google.com/{PROJECT}",
        "iat": now, "exp": now + 600,
        "firebase": {"sign_in_provider": "password"},
    }) + "."


def value(obj):
    if isinstance(obj, dict):
        return {"mapValue": {"fields": {k: value(v) for k, v in obj.items()}}}
    if isinstance(obj, bool):
        return {"booleanValue": obj}
    if isinstance(obj, int):
        return {"integerValue": str(obj)}
    if isinstance(obj, float):
        return {"doubleValue": obj}
    if obj is None:
        return {"nullValue": None}
    return {"stringValue": obj}


def exercise(port):
    if not 1 <= port <= 65535:
        raise ValueError("local port required")
    url = f"http://127.0.0.1:{port}/v1/{DATABASE}"

    def call(path, payload=None, bearer=None, want=200):
        headers = {"Content-Type": "application/json"}
        if bearer:
            headers["Authorization"] = "Bearer " + bearer
        request = Request(url + path, data=None if payload is None else json.dumps(payload).encode(),
                          headers=headers)
        try:
            with urlopen(request, timeout=10) as res:
                assert res.status == want, (res.status, want, path)
                return json.load(res)
        except HTTPError as err:
            assert err.code == want, (err.code, want, path, err.read().decode())
            return None

    owner = token("fixture")
    peer = token("peer")
    def write(path, data, bearer=owner, clock=(), remove=(), raw=None, replace=False, want=200):
        props = {k: value(v) for k, v in data.items()} | (raw or {})
        change = {"update": {"name": f"{DATABASE}/{path}", "fields": props}}
        if not replace:
            change["updateMask"] = {"fieldPaths": [*props, *remove]}
        if clock:
            change["updateTransforms"] = [
                {"fieldPath": k, "setToServerValue": "REQUEST_TIME"} for k in clock]
        return call(":commit", {"writes": [change]}, bearer, want)

    config = "config/community"
    write(config, dict(enabled=True, publicReadEnabled=True, writesEnabled=True),
          bearer="owner", replace=True)
    write("communityAccountErasureAccountGenerations/fixture", {"createdAtMs": 1234},
          bearer="owner", replace=True)
    def draft(slot):
        path = f"designs/fixture_{slot}"
        write(path, dict(ownerUid="fixture", slot=str(slot), title="Synthetic cursor",
                         description="", category="classic", version=1,
                         pointer=dict(shape="Arrow", fill=-1, outline=-1, size=24,
                                      stroke=1, opacity=1.0, x=.1, y=.1),
                         hasImage=False, status="draft", rating=0),
              clock=("createdAt", "updatedAt"), replace=True)
        return path

    first, legacy, enforce, hidden_draft = draft(1), draft(2), draft(3), draft(4)
    call("/" + first, want=403)
    write(first, {"title": "Draft attempt"}, clock=("updatedAt", "publishedAt"), want=403)
    write(first, {"status": "published"}, bearer=peer, clock=("updatedAt", "publishedAt"), want=403)
    write(first, {"status": "published"}, clock=("updatedAt",),
          raw={"publishedAt": {"timestampValue": "2020-01-01T00:00:00Z"}}, want=403)
    write(first, {"status": "published"}, clock=("updatedAt", "publishedAt"))
    row = call("/" + first)["fields"]
    assert row["publishedAt"] == row["updatedAt"] != row["createdAt"]
    write(first, {}, clock=("updatedAt", "publishedAt"), want=403)
    write(first, {"status": "hidden"}, clock=("updatedAt",), remove=("publishedAt",), want=403)
    proof = value(dict(prior="published", generationMs=1234))
    proof["mapValue"]["fields"].update(incarnation=row["createdAt"])
    write(first, {"status": "hidden"}, raw={"ownerManualHide": proof},
          clock=("updatedAt", "ownerManualHide.hiddenAt"))
    call("/" + first, want=403)
    write(first, {"status": "published"}, remove=("ownerManualHide",), clock=("updatedAt", "publishedAt"), want=403)
    write(first, {"status": "published"}, remove=("ownerManualHide",), clock=("updatedAt",))
    assert call("/" + first)["fields"]["publishedAt"] == row["publishedAt"]

    draft_fields = call("/" + hidden_draft, bearer=owner)["fields"]
    draft_proof = value(dict(prior="draft", generationMs=1234))
    draft_proof["mapValue"]["fields"].update(incarnation=draft_fields["createdAt"])
    write(hidden_draft, {"status": "hidden"}, raw={"ownerManualHide": draft_proof},
          clock=("updatedAt", "ownerManualHide.hiddenAt"))
    write(hidden_draft, {"status": "draft"}, remove=("ownerManualHide",), clock=("updatedAt",))
    assert "publishedAt" not in call("/" + hidden_draft, bearer=owner)["fields"]

    write(legacy, {"status": "published"}, clock=("updatedAt",))
    assert "publishedAt" not in call("/" + legacy)["fields"]
    write(config, {"requireVectorPublicationTimestamp": True}, bearer="owner")
    write(enforce, {"status": "published"}, clock=("updatedAt",), want=403)
    write(enforce, {"status": "published"}, clock=("updatedAt", "publishedAt"))
    fifth, sixth, seventh = draft(5), draft(6), draft(7)
    for path in (fifth, sixth, seventh):
        write(path, {"status": "published"}, clock=("updatedAt", "publishedAt"))

    def latest():
        rows = call(":runQuery", {"structuredQuery": {
            "from": [{"collectionId": "designs"}],
            "where": {"fieldFilter": {"field": {"fieldPath": "status"}, "op": "EQUAL",
                                        "value": {"stringValue": "published"}}},
            "orderBy": [{"field": {"fieldPath": key}, "direction": "DESCENDING"}
                        for key in ("publishedAt", "__name__")],
            "limit": 3,
        }})
        return [r["document"]["name"].rsplit("/", 1)[1] for r in rows if "document" in r]

    assert latest() == ["fixture_7", "fixture_6", "fixture_5"], latest()
    latest_field = call("/" + seventh)["fields"]
    hide_proof = value(dict(prior="published", generationMs=1234))
    hide_proof["mapValue"]["fields"].update(incarnation=latest_field["createdAt"])
    write(seventh, {"status": "hidden"}, raw={"ownerManualHide": hide_proof},
          clock=("updatedAt", "ownerManualHide.hiddenAt"))
    call("/" + seventh, want=403)
    assert latest() == ["fixture_6", "fixture_5", "fixture_3"], latest()
    write(seventh, {"status": "published"}, remove=("ownerManualHide",), clock=("updatedAt",))
    assert call("/" + seventh)["fields"]["publishedAt"] == latest_field["publishedAt"]
    assert latest() == ["fixture_7", "fixture_6", "fixture_5"], latest()
    # Trusted deletion is a fixture action; the guest read must disappear even at the same URL.
    call(":commit", {"writes": [{"delete": f"{DATABASE}/{seventh}"}]}, bearer="owner")
    call("/" + seventh, want=403)
    assert latest() == ["fixture_6", "fixture_5", "fixture_3"], latest()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    exercise(parser.parse_args().port)
    print("PASS: real Firestore rules enforce first-publication timestamp and preserve it on restore")
