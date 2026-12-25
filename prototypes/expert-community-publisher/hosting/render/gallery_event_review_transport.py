"""Unmounted, default-off normal PR transport for one current Regular gallery event.

Only an internal protected caller may supply independently observed StageProof.
No route, flags, secret provisioning, dispatch, main write or auto-merge here.
The existing selected-only Gallery Events App key remains in Render.
"""
from dataclasses import dataclass
import json
import re
from time import time
from urllib.parse import urlencode
from urllib.request import ProxyHandler, Request, build_opener

import jwt

from gallery_event_app_sender import (ACTOR_ID, API, APP_ID, INSTALL, INSTALLATION_BEARER,
                                      KEY, REPO_ID, REPOSITORY)
from regular_gallery_dispatch import _NoRedirect

PULLS = API + "/repos/" + REPOSITORY + "/pulls"
LIBRARY = "docs/community-cursor-library"
BRIDGE_ALIAS = "ad0ba6aab6c0b3c0ce02e5294a93dab8"


def _matches(value, pattern):
    return type(value) is str and re.fullmatch(pattern, value) is not None


@dataclass(frozen=True)
class StageProof:
    # Produced from independently authenticated main/run/branch/diff and native receipt
    # observations, never deserialized from an event or request as authority.
    run_id: str
    source: str
    commit: str
    wake: str
    stem: str
    creator_alias: str
    repository: str
    main: str
    head_ref: str
    parents: tuple
    changed_paths: frozenset
    run_verified: bool
    receipt_current: bool
    diff_verified: bool


def _verified(proof):
    if type(proof) is not StageProof:
        return False
    if not (_matches(proof.run_id, r"[1-9][0-9]{0,19}") and
            _matches(proof.source, r"[a-f0-9]{40}") and
            _matches(proof.commit, r"[a-f0-9]{40}") and proof.commit != proof.source and
            _matches(proof.wake, r"[a-f0-9]{64}") and
            _matches(proof.stem, r"cursor-[a-f0-9]{64}") and
            _matches(proof.creator_alias, r"[a-f0-9]{32}")):
        return False
    handle = "pixel_otter_0260" if proof.creator_alias == BRIDGE_ALIAS else "creator_" + proof.creator_alias
    wanted = frozenset(("docs/community-cursor-event-index.json", LIBRARY + "/README.md",
        LIBRARY + "/asset-index.json", LIBRARY + "/cursors/" + proof.stem + ".md",
        LIBRARY + "/creators/" + handle + "/README.md"))
    return (proof.repository == REPOSITORY and proof.main == proof.source and
            proof.head_ref == "automation/community-typed-event-" + proof.source + "-" + proof.wake and
            proof.parents == (proof.source,) and type(proof.changed_paths) is frozenset and
            proof.changed_paths == wanted and proof.run_verified is True and
            proof.receipt_current is True and proof.diff_verified is True)


def _read_key():
    with KEY.open("rb") as stream:
        return stream.read(8193)


def _issue(transport, load_key, clock, sign):
    key = load_key()
    if type(key) is not bytes or not 1 <= len(key) <= 8192:
        raise ValueError("unavailable")
    now = int(clock())
    assertion = sign({"iss": APP_ID, "iat": now - 30, "exp": now + 300}, key, algorithm="RS256")
    data = _json_request(transport, INSTALL, assertion, "POST", 201,
                         {"repository_ids": [REPO_ID], "permissions": {"pull_requests": "write"}}, 16384)
    repos = data["repositories"]
    if (data["permissions"] not in ({"pull_requests": "write"}, {"pull_requests": "write", "metadata": "read"}) or
            type(repos) is not list or len(repos) != 1 or type(repos[0]) is not dict or
            repos[0].get("id") != REPO_ID or repos[0].get("full_name") != REPOSITORY or
            not _matches(data["token"], INSTALLATION_BEARER.pattern)):
        raise ValueError("unavailable")
    return data["token"]


def _json_request(transport, url, bearer, method, expected, data=None, limit=65536):
    request = Request(url, data=None if data is None else json.dumps(data, separators=(",", ":")).encode("ascii"),
                      method=method, headers={"Authorization": "Bearer " + bearer,
                      "Accept": "application/vnd.github+json", "Content-Type": "application/json",
                      "X-GitHub-Api-Version": "2026-03-10", "User-Agent": "Pointify-Preview-Gallery-Review"})
    with transport(request, timeout=4) as response:
        if response.status != expected or response.geturl() != url:
            raise ValueError("unavailable")
        body = response.read(limit + 1)
    if not 1 <= len(body) <= limit:
        raise ValueError("unavailable")
    return json.loads(body)


def create_normal_review(observe, *, enabled=False, open_request=None, load_key=None, clock=time, sign=jwt.encode):
    """Create at most one ordinary PR, never approve/merge, never retry a write.

    observe() must independently re-read fresh native current receipt and GitHub
    run/source/parent/full changed paths and content before a write. An ambiguous
    post response is unavailable, never a reason to create a second PR. This seam
    is deliberately not mounted until that trusted observation caller exists.
    """
    if enabled is not True or not callable(observe):
        return None
    try:
        proof = observe()
        if not _verified(proof):
            return None
        transport = open_request or build_opener(ProxyHandler({}), _NoRedirect()).open
        token = _issue(transport, load_key or _read_key, clock, sign)
        query = urlencode({"state": "all", "head": REPOSITORY.split("/")[0] + ":" + proof.head_ref,
                           "base": "main", "per_page": 2})
        existing = _json_request(transport, PULLS + "?" + query, token, "GET", 200)
        if type(existing) is not list or existing or observe() != proof:
            return None
        payload = {"head": proof.head_ref, "base": "main", "draft": False,
                   "title": "Stage one verified Regular community cursor",
                   "body": "Generated gallery files only. Normal required review and checks apply."}
        result = _json_request(transport, PULLS, token, "POST", 201, payload)
        # PR creation by ref has no expectedHeadOid input. Re-read immediately;
        # if either ref drifted, do not endorse, merge, close, edit or repeat it.
        if (type(result) is not dict or type(result.get("number")) is not int or result["number"] <= 0 or
                result.get("state") != "open" or result.get("draft") is not False or
                result["user"]["id"] != int(ACTOR_ID) or
                result["head"]["repo"]["id"] != REPO_ID or result["base"]["repo"]["id"] != REPO_ID or
                result["head"]["ref"] != proof.head_ref or result["head"]["sha"] != proof.commit or
                result["base"]["ref"] != "main" or result["base"]["sha"] != proof.source or observe() != proof):
            return None
        return result["number"]
    except Exception:
        # No key, token, URL, or untrusted response in diagnostics.
        return None


if __name__ == "__main__":
    # Local fixture only. Never loads the actual key, signs a real assertion or opens network.
    import unittest
    from dataclasses import replace
    from io import BytesIO

    class TestReview(unittest.TestCase):
        def setUp(self):
            self.calls = []
            source, commit, wake, stem, alias = "a"*40, "b"*40, "c"*64, "cursor-"+"d"*64, "e"*32
            ref = "automation/community-typed-event-"+source+"-"+wake
            paths = frozenset(("docs/community-cursor-event-index.json", LIBRARY+"/README.md", LIBRARY+"/asset-index.json",
                LIBRARY+"/cursors/"+stem+".md", LIBRARY+"/creators/creator_"+alias+"/README.md"))
            self.proof = StageProof("12", source, commit, wake, stem, alias, REPOSITORY, source, ref,
                                    (source,), paths, True, True, True)
            self.permissions = {"pull_requests":"write", "metadata":"read"}
            self.existing = []

        def fake(self, request, timeout):
            data = json.loads(request.data) if request.data else None
            self.calls.append((request.get_method(), request.full_url, data))
            if request.full_url == INSTALL:
                code, value = 201, {"token":"ghs_"+"x"*32, "permissions":self.permissions,
                    "repositories":[{"id":REPO_ID,"full_name":REPOSITORY}]}
            elif request.get_method() == "GET":
                code, value = 200, self.existing
            else:
                code, value = 201, {"number":42,"state":"open","draft":False,"user":{"id":int(ACTOR_ID)},
                    "head":{"repo":{"id":REPO_ID},"ref":self.proof.head_ref,"sha":self.proof.commit},
                    "base":{"repo":{"id":REPO_ID},"ref":"main","sha":self.proof.source}}
            response = BytesIO(json.dumps(value).encode("ascii"))
            response.status = code
            response.geturl = lambda: request.full_url
            return response

        def run_review(self, observe=None, enabled=True):
            return create_normal_review(observe or (lambda:self.proof), enabled=enabled,
                open_request=self.fake, load_key=lambda:b"synthetic", clock=lambda:1000,
                sign=lambda *a,**k:"fixture-assertion")

        def test_exact_scope_and_ordinary_pr(self):
            self.assertEqual(self.run_review(),42)
            self.assertEqual(self.calls[0],("POST",INSTALL,{"repository_ids":[REPO_ID],"permissions":{"pull_requests":"write"}}))
            self.assertEqual(self.calls[2][0:2],("POST",PULLS))
            self.assertEqual(self.calls[2][2]["head"],self.proof.head_ref)
            self.assertEqual(len(self.calls),3)

        def test_default_off_and_invalid_proof(self):
            self.assertIsNone(self.run_review(enabled=False))
            for change in ({"main":"f"*40},{"run_verified":False},{"receipt_current":False},
                           {"diff_verified":False},{"head_ref":"main"},{"parents":()},
                           {"changed_paths":self.proof.changed_paths|{"app/build.gradle.kts"}}):
                self.assertIsNone(self.run_review(lambda:replace(self.proof,**change)))
            self.assertEqual(self.calls,[])

        def test_broad_scope_duplicate_and_stale_proof_no_pr(self):
            self.permissions["contents"]="write"
            self.assertIsNone(self.run_review())
            self.assertEqual(len(self.calls),1)
            self.permissions.pop("contents")
            self.existing=[{"number":42}]
            self.assertIsNone(self.run_review())
            self.assertEqual(len(self.calls),3)
            self.existing=[]
            proofs=iter((self.proof,replace(self.proof,receipt_current=False)))
            self.assertIsNone(self.run_review(lambda:next(proofs)))
            self.assertEqual(len(self.calls),5)

    unittest.main()
