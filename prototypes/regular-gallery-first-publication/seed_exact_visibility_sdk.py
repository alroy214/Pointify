#!/usr/bin/env python3
"""Only loopback demo Auth emulator; no password/token/code logging or real identity."""
import json
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

PROJECT = "demo-pointify-community"
ORIGIN = "http://127.0.0.1:9099"
EMAIL = "visibility-owner@pointify-demo.invalid"
PASSWORD = "DemoOnly-Regular-123!"


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def call(path, payload=None):
    url = ORIGIN + path
    opener = build_opener(ProxyHandler({}), NoRedirect())
    if payload is None:
        request = Request(url, method="GET")
    else:
        request = Request(url, data=json.dumps(payload).encode("ascii"), method="POST",
                          headers={"Content-Type": "application/json"})
    with opener.open(request, timeout=10) as response:
        assert response.status == 200 and response.geturl() == url
        content = response.read(65537)
    assert 0 < len(content) <= 65536
    return json.loads(content)


def auth(action, payload):
    assert action in {"signUp", "sendOobCode", "update", "signInWithPassword"}
    return call("/identitytoolkit.googleapis.com/v1/accounts:" + action + "?" +
                urlencode({"key": "fake-demo-key"}), payload)


def seed():
    signup = auth("signUp", {"email": EMAIL, "password": PASSWORD, "returnSecureToken": True})
    assert signup["email"] == EMAIL
    auth("sendOobCode", {"requestType": "VERIFY_EMAIL", "idToken": signup["idToken"]})
    pending = call("/emulator/v1/projects/" + PROJECT + "/oobCodes")["oobCodes"]
    codes = [item["oobCode"] for item in pending if item.get("email") == EMAIL
             and item.get("requestType") == "VERIFY_EMAIL"]
    assert len(codes) == 1 and type(codes[0]) is str and codes[0]
    verified = auth("update", {"oobCode": codes[0]})
    assert verified["email"] == EMAIL and verified["emailVerified"] is True
    login = auth("signInWithPassword", {"email": EMAIL, "password": PASSWORD, "returnSecureToken": True})
    assert login["localId"] == signup["localId"] and login["email"] == EMAIL
    print("Verified synthetic local Auth owner is ready")


if __name__ == "__main__":
    try:
        seed()
    except Exception:
        raise SystemExit("Synthetic local Auth fixture unavailable") from None
