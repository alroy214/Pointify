"""Fixed manual owner review/apply client. Never run automatically or print tokens."""
import json
import os
import re
import sys
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

BASE = "https://pointify-expert-preview-backup.onrender.com/api/expert/v2/gallery/"
REVIEW = "urn:pointify:render:preview:legacy-regular-review:v1"
APPLY = "urn:pointify:render:preview:legacy-regular-owner-repair:v1"
PURPOSE = "pointify-preview-legacy-regular-create-only:v1"


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        raise ValueError("redirect denied")


def fetch(url, headers, *, body=None, timeout=15):
    with build_opener(NoRedirect()).open(Request(url, data=body, headers=headers), timeout=timeout) as response:
        if response.status != 200 or response.headers.get("Content-Encoding") or response.headers.get_content_type() != "application/json":
            raise ValueError("unexpected response")
        data = response.read(16385)
        if len(data) > 16384:
            raise ValueError("response too large")
    return json.loads(data)


def oidc(audience):
    url = os.environ["ACTIONS_ID_TOKEN_REQUEST_URL"]
    parts = urlsplit(url)
    if (parts.scheme != "https" or not parts.hostname or not parts.hostname.endswith(".actions.githubusercontent.com")
            or parts.username or parts.password or parts.port not in (None, 443) or parts.fragment):
        raise ValueError("OIDC endpoint denied")
    token = fetch(url + ("&" if parts.query else "?") + urlencode({"audience": audience}),
                  {"Authorization": "Bearer " + os.environ["ACTIONS_ID_TOKEN_REQUEST_TOKEN"]})["value"]
    if type(token) is not str or len(token) > 8000 or not re.fullmatch(r"[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+", token):
        raise ValueError("invalid OIDC token")
    return "Bearer " + token


def run(mode):
    run_id = os.environ["GITHUB_RUN_ID"]
    if (os.environ["GITHUB_REPOSITORY"] != "alroy214/Pointify" or os.environ["GITHUB_REF"] != "refs/heads/main"
            or os.environ["GITHUB_ACTOR_ID"] != "31711733" or os.environ["GITHUB_EVENT_NAME"] != "workflow_dispatch"
            or os.environ["GITHUB_RUN_ATTEMPT"] != "1" or not re.fullmatch(r"[1-9][0-9]{0,19}", run_id)):
        raise ValueError("manual owner main only")
    commit = os.environ.get("REVIEW_COMMITMENT", "")
    if mode == "review" and not commit:
        audience, route = REVIEW, "legacy-regular-review"
    elif mode == "apply" and re.fullmatch(r"[a-f0-9]{64}", commit):
        audience, route = APPLY, "legacy-regular-repair"
    else:
        raise ValueError("invalid mode")
    headers = {"Authorization": oidc(audience), "Content-Type": "application/json",
               "X-Pointify-Run-Id": run_id, "X-Pointify-Run-Attempt": "1"}
    if mode == "apply":
        headers["X-Pointify-Repair-Authorization"] = oidc(APPLY + ":commitment:" + commit)
    result = fetch(BASE + route, headers, body=b"{}", timeout=125)
    if mode == "review":
        expected = {"schema", "witnessed", "missing", "outsideApproved", "captions", "purpose", "commitment", "expiresInSeconds"}
        if (type(result) is not dict or set(result) != expected or result["purpose"] != PURPOSE
                or result["schema"] != 1 or result["expiresInSeconds"] != 300
                or not all(type(result[key]) is int for key in ("witnessed", "missing", "outsideApproved"))
                or not 0 <= result["outsideApproved"] <= result["missing"] <= result["witnessed"] <= 6
                or not 1 <= result["missing"] <= 3 or type(result["captions"]) is not list
                or len(result["captions"]) != result["missing"]
                or any(type(value) is not str or re.fullmatch(r"Vector|Pointer (?:[1-9]|10)", value) is None for value in result["captions"])
                or type(result["commitment"]) is not str or re.fullmatch(r"[a-f0-9]{64}", result["commitment"]) is None):
            raise ValueError("unexpected review receipt")
        summary = ("## Owner review: create derived sidecars only\n"
                   f"Witnessed: {result['witnessed']}; missing: {result['missing']}; outside old batch: {result['outsideApproved']}\n\n"
                   "Canonical captions: " + ", ".join(result["captions"]) + "\n\n"
                   "Approve the entire exact witnessed set, not individual caption matches. No apply came from this run.\n\n"
                   "Exact commitment (expires 5 minutes after review): \n\n" + result["commitment"] + "\n")
    else:
        if type(result) is not dict or set(result) != {"schema", "created"} or result["schema"] != 1 or type(result["created"]) is not int or not 1 <= result["created"] <= 3:
            raise ValueError("unexpected repair receipt")
        summary = f"## Create-only repair\nDerived sidecars created: {result['created']}\nNo selector or asset payload returned.\n"
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as output:
        output.write(summary)


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise ValueError("invalid invocation")
        run(sys.argv[1])
    except Exception:
        # Never emit exception content, response bodies, credentials or retry.
        print("Manual owner legacy repair request failed closed.", file=sys.stderr)
        raise SystemExit(1) from None
