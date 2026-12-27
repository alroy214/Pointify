"""Protected current-only normal PR caller. Source-only; no live mount or flags.

The event writer's signed OIDC run/source binds the request. The server obtains
fresh native receipt and exact public GitHub objects itself; request values are
selectors, never caller assertions. No merge, retirement, direct writes or retry.
"""
from base64 import b64decode
from copy import deepcopy
from hashlib import sha1, sha256
import json
import os
import re
from time import monotonic, time
import jwt
from urllib.error import HTTPError
from urllib.parse import quote
from urllib.request import ProxyHandler, Request, build_opener

from firestore_server import gallery_deadline_scope
from gallery_event_app_sender import (ACTOR_ID, API, REPO_ID, REPOSITORY, APP_ID, INSTALL,
                                      INSTALLATION_BEARER, KEY, SCOPE)
from gallery_event_review_transport import BRIDGE_ALIAS, LIBRARY, StageProof, create_normal_review
from regular_event_runtime import _result
from regular_downstream_outcome import (PHASES, HISTORICAL_RUN_ID, HISTORICAL_SOURCE,
    HISTORICAL_WIRE_SHA256, record_verified_workflow_phase, verify_review_mutation_grant,
    TRIANGLE_RUN_ID, TRIANGLE_SOURCE, TRIANGLE_ALIAS, TRIANGLE_STEM, TRIANGLE_PNG, TRIANGLE_PROFILE,
    DIAMOND_RUN_ID, DIAMOND_SOURCE, diamond_exact_wire, verify_prewrite_failure_grant)
from regular_event_v2_adapter import _decode, receive_current
from regular_gallery_dispatch import _NoRedirect
from regular_gallery_github_library import (CLAIMS, EVENT_WRITER_AUDIENCE, EVENT_WRITER_ENVIRONMENT,
                                            EVENT_WRITER_WORKFLOW)
from regular_gallery_github_read import _reply, _verify

ROUTE = "/api/expert/v2/gallery/current-regular-review"
REPO = API + "/repos/" + REPOSITORY
LEDGER = LIBRARY + "/asset-index.json"
EVENTS = "docs/community-cursor-event-index.json"
INDEX = LIBRARY + "/README.md"
ASSET_URL = "https://github.com/" + REPOSITORY + "/releases/download/community-cursor-library/"
MAX_FILE = 131072
MAX_MESSAGE = 1100
# Post-claim old/main/ref checks (5), three review observations with immutable
# cache (17 + 6 + 6) and two spare public core reads. Fail before consumption
# if the actual current shared GitHub budget cannot cover the route.
HISTORICAL_REMAINING_CORE_READS = 36
HISTORICAL_CONTENTS_READ_SOURCE = "POINTIFY_RENDER_GALLERY_HISTORICAL_CONTENTS_READ_SOURCE"
CURRENT_CONTENTS_READ_V1 = "POINTIFY_RENDER_GALLERY_CURRENT_CONTENTS_READ_V1"
TRIANGLE_REDRIVE_SOURCE = "POINTIFY_RENDER_GALLERY_TRIANGLE_BEGIN_FAILURE_REDRIVE_SOURCE"
DIAMOND_REDRIVE_SOURCE = "POINTIFY_RENDER_GALLERY_DIAMOND_BEGIN_FAILURE_REDRIVE_SOURCE"
DIAMOND_DIAGNOSTIC_FLAG = "POINTIFY_RENDER_GALLERY_DIAMOND_CURRENT_DIAGNOSTIC_SOURCE"
DIAMOND_DIAGNOSTIC_SOURCE = "c08a370011a9660e0abc271cce68e1bbc44cc75e"
CURRENT_REMAINING_CORE_READS = 36
NATIVE_NAME = re.compile(r"@(cosmic|lunar|swift|amber|mint|nova|quiet|solar|pixel|misty|coral|cloud|glow|silver|frost|velvet)"
                         r"_(otter|fox|owl|panda|gecko|moth|comet|mouse|finch|robot|quokka|koala|rabbit|whale|lynx|frog)_[0-9]{4}")


def need(ok):
    if not ok:
        raise ValueError("unavailable")


def matches(value, pattern):
    return type(value) is str and re.fullmatch(pattern, value) is not None


def pairs(items):
    result = dict(items)
    need(len(result) == len(items))
    return result


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=True)


def _request(env):
    length = env.get("CONTENT_LENGTH")
    need(env.get("REQUEST_METHOD") == "POST" and env.get("CONTENT_TYPE") == "application/json" and
         not env.get("QUERY_STRING") and not env.get("HTTP_TRANSFER_ENCODING") and not env.get("HTTP_CONTENT_ENCODING") and
         matches(length, r"[1-9][0-9]{0,3}") and int(length) <= MAX_MESSAGE)
    data = env["wsgi.input"].read(int(length))
    need(type(data) is bytes and len(data) == int(length))
    value = json.loads(data.decode("ascii"), object_pairs_hook=pairs)
    need(type(value) is dict and matches(value.get("source"), r"[a-f0-9]{40}") and
         matches(value.get("runId"), r"[1-9][0-9]{0,19}"))
    if "phase" in value:
        need(set(value) == {"wire", "source", "runId", "phase"} and value["phase"] in PHASES)
    else:
        need(set(value) == {"wire", "source", "commit", "runId"} and
             matches(value["commit"], r"[a-f0-9]{40}") and value["commit"] != value["source"])
    raw = canonical(value["wire"])
    _decode(raw)  # native canonical typed-current event only
    return value, raw


def _claims(value):
    return CLAIMS | {"workflow_ref": EVENT_WRITER_WORKFLOW, "job_workflow_ref": EVENT_WRITER_WORKFLOW,
        "environment": EVENT_WRITER_ENVIRONMENT, "actor_id": ACTOR_ID,
        "sub": CLAIMS["sub"].replace(CLAIMS["environment"], EVENT_WRITER_ENVIRONMENT),
        "sha": value["source"], "workflow_sha": value["source"], "job_workflow_sha": value["source"],
        "run_id": value["runId"], "run_attempt": "1"}


class PublicGithub:
    """Fixed reads; the two historic Actions GETs use a scoped installation token.

    The separately gated historical content lane allows only the exact same
    repository proof GETs. Ordinary content remains anonymous unless separately
    enabled for the authenticated current-review grant. Cache only
    immutable commit-addressed data, per request; never forward redirects.
    """
    def __init__(self, request=None, *, historical_env=None, load_key=None, clock=time):
        self.open = request or build_opener(ProxyHandler({}), _NoRedirect()).open
        self._files = {}
        self._commits = {}
        self.remaining = None
        self.actions_remaining = None
        self.contents_remaining = None
        self.authenticated_remaining = None
        self._historical_contents = False
        self._ordinary_contents = False
        self._ordinary_reads = 0
        self._historical_source = None
        self._historical_commit = None
        self._historical_wire = None
        self._contents_paths = set()
        self._bound_files = None
        self._bound_release = None
        self._historical_env = os.environ if historical_env is None else historical_env
        self._load_key = load_key or self._read_key
        self._clock = clock
        self._historical_allowed = False
        self._actions_run_id = HISTORICAL_RUN_ID
        self._actions_token = None

    @staticmethod
    def _read_key():
        with KEY.open("rb") as file:
            return file.read(8193)

    def begin_historical_actions(self, raw, source):
        # Only the already-approved historical wire, source and exact Preview
        # service may obtain an Actions read token. No arbitrary run selector.
        env = self._historical_env
        need(not self._historical_allowed and type(raw) is str and raw.isascii()
             and sha256(raw.encode("ascii")).hexdigest() == HISTORICAL_WIRE_SHA256
             and matches(source, r"[a-f0-9]{40}") and source != HISTORICAL_SOURCE
             and any(env.get(flag) == source for flag in (
                 "POINTIFY_RENDER_GALLERY_HISTORICAL_CURRENT_REDRIVE_SOURCE",
                 "POINTIFY_RENDER_GALLERY_HISTORICAL_CURRENT_DIAGNOSTIC_SOURCE"))
             and all(env.get(key) == value for key, value in SCOPE.items()))
        self._configure_contents(raw, source, for_actions=True)
        self._historical_allowed = True

    def begin_triangle_actions(self, raw, source, receipt):
        # Only exact reviewed same-source Run7 and authoritative public target.
        env = self._historical_env
        need(not self._historical_allowed and not self._historical_contents
             and source == TRIANGLE_SOURCE and env.get(TRIANGLE_REDRIVE_SOURCE) == source
             and env.get(CURRENT_CONTENTS_READ_V1) == "1"
             and all(env.get(key) == value for key, value in SCOPE.items())
             and _triangle_receipt_matches(raw, receipt))
        # Existing approved Actions+Contents read only; same main/old ref.
        self._configure_contents_lane(raw, source)
        self._actions_run_id = TRIANGLE_RUN_ID
        self._historical_allowed = True

    def begin_diamond_actions(self, raw, source, receipt, *, diagnostic=False):
        # Exact independently observed Run9 only, approved next writer SHA, no write token.
        env = self._historical_env
        wire = _json_text(raw)
        need(not self._historical_allowed and not self._historical_contents
             and diamond_exact_wire(raw) and matches(source, r"[a-f0-9]{40}")
             and source != DIAMOND_SOURCE
             and ((diagnostic is False and env.get(DIAMOND_REDRIVE_SOURCE) == source)
                  or (diagnostic is True and source == DIAMOND_DIAGNOSTIC_SOURCE
                      and env.get(DIAMOND_DIAGNOSTIC_FLAG) == source
                      and not env.get(DIAMOND_REDRIVE_SOURCE)))
             and env.get(CURRENT_CONTENTS_READ_V1) == "1"
             and all(env.get(key) == value for key, value in SCOPE.items())
             and receipt["event"] == wire["event"] and receipt["locator"] == wire["event"]["wake"])
        self._configure_contents_lane(raw, source)
        old_branch = "automation/community-typed-event-" + DIAMOND_SOURCE + "-" + wire["event"]["wake"]
        self._contents_paths.add("/git/ref/heads/" + old_branch)
        self._actions_run_id = DIAMOND_RUN_ID
        self._historical_allowed = True

    def begin_prewrite_absence(self, value, raw, authorize):
        # No token until exact OIDC (route) and durable same-run phase proof.
        env = self._historical_env
        if not env.get(CURRENT_CONTENTS_READ_V1):
            return
        if sha256(raw.encode("ascii")).hexdigest() == HISTORICAL_WIRE_SHA256:
            return  # Historical lane is unchanged.
        source = value["source"]
        need(env.get(CURRENT_CONTENTS_READ_V1) == "1"
             and all(env.get(key) == expected for key, expected in SCOPE.items())
             and value["phase"] == "prewrite_failed" and canonical(value["wire"]) == raw
             and matches(source, r"[a-f0-9]{40}") and not self._historical_allowed
             and callable(authorize) and authorize() is True)
        self._configure_contents_lane(raw, source)
        self._ordinary_contents = True

    def _configure_contents(self, raw, source, commit=None, *, for_actions=False):
        env = self._historical_env
        approved = env.get(HISTORICAL_CONTENTS_READ_SOURCE)
        if not approved:
            return
        need(approved == source and matches(source, r"[a-f0-9]{40}") and source != HISTORICAL_SOURCE
             and type(raw) is str and raw.isascii()
             and sha256(raw.encode("ascii")).hexdigest() == HISTORICAL_WIRE_SHA256
             and all(env.get(key) == value for key, value in SCOPE.items())
             and (commit is None or matches(commit, r"[a-f0-9]{40}")))
        self._configure_contents_lane(raw, source, commit, for_actions=for_actions)

    def _configure_contents_lane(self, raw, source, commit=None, *, for_actions=False):
        _decode(raw)
        need(not self._historical_contents)
        self._historical_wire = json.loads(raw, object_pairs_hook=pairs)
        self._historical_contents = True
        self._historical_source, self._historical_commit = source, commit
        wake = self._historical_wire["event"]["wake"]
        candidate = "automation/community-typed-event-" + source + "-" + wake
        old_branch = "automation/community-typed-event-" + HISTORICAL_SOURCE + "-" + wake
        self._contents_paths = {"/git/ref/heads/main", "/git/ref/heads/" + candidate,
                                "/releases/tags/community-cursor-library"}
        if for_actions:
            self._contents_paths.add("/git/ref/heads/" + old_branch)
        if commit is not None:
            self._contents_paths.add("/commits/" + commit + "?per_page=100")

    def begin_historical_review(self, value, raw):
        # Only after protected OIDC and the exact durable review grant. A
        # separately minted token here has contents:read only, never Actions.
        if (type(raw) is str and raw.isascii()
                and sha256(raw.encode("ascii")).hexdigest() == HISTORICAL_WIRE_SHA256):
            self._configure_contents(raw, value["source"], commit=value["commit"])

    def begin_current_review(self, value, raw):
        # Called only after the route verified OIDC and the exact durable
        # mutation_started grant. Never grant historical Ring through this lane.
        need(type(raw) is str and raw.isascii() and canonical(value["wire"]) == raw)
        if sha256(raw.encode("ascii")).hexdigest() == HISTORICAL_WIRE_SHA256:
            self.begin_historical_review(value, raw)
            return
        env = self._historical_env
        if not env.get(CURRENT_CONTENTS_READ_V1):
            return
        source, commit = value["source"], value["commit"]
        need(env.get(CURRENT_CONTENTS_READ_V1) == "1"
             and all(env.get(key) == expected for key, expected in SCOPE.items())
             and matches(source, r"[a-f0-9]{40}") and matches(commit, r"[a-f0-9]{40}")
             and source != commit and not self._historical_allowed)
        self._configure_contents_lane(raw, source, commit)
        self._ordinary_contents = True

    def _check_ordinary_budget(self):
        if self._ordinary_contents:
            minimum = CURRENT_REMAINING_CORE_READS if self._ordinary_reads == 0 else 1
            need(type(self.contents_remaining) is int and self.contents_remaining >= minimum)
            self._ordinary_reads += 1

    def bind_historical_files(self, receipt):
        if not self._historical_contents:
            return
        wire = self._historical_wire
        meta = receipt["metadata"]
        need(receipt["event"] == wire["event"] and receipt["locator"] == wire["event"]["wake"]
             and meta["creatorAlias"] == wire["creatorAlias"] and meta["publicationId"] == wire["publicationId"]
             and matches(meta["stem"], r"cursor-[a-f0-9]{64}"))
        handle = "pixel_otter_0260" if wire["creatorAlias"] == BRIDGE_ALIAS else "creator_" + wire["creatorAlias"]
        files = (EVENTS, INDEX, LEDGER, LIBRARY+"/cursors/"+meta["stem"]+".md",
                 LIBRARY+"/creators/"+handle+"/README.md")
        need(self._bound_files is None or self._bound_files == files)
        self._bound_files = files
        refs = (self._historical_source,) if self._historical_commit is None else (self._historical_source, self._historical_commit)
        self._contents_paths.update("/contents/" + quote(path, safe="/") + "?ref=" + ref for path in files for ref in refs)

    def _rate(self, headers):
        if headers is None or headers.get("X-RateLimit-Resource") != "core":
            return None
        remaining, limit = headers.get("X-RateLimit-Remaining"), headers.get("X-RateLimit-Limit")
        if (matches(remaining, r"[0-9]{1,10}") and matches(limit, r"[1-9][0-9]{0,9}")
                and 0 <= int(remaining) <= int(limit)):
            return int(remaining)
        return None

    def _log_rate_failure(self, lane, error):
        if error.code not in (403, 429):
            return
        headers = error.headers
        remaining = self._rate(headers)
        reset = headers.get("X-RateLimit-Reset") if headers else None
        retry = headers.get("Retry-After") if headers else None
        reset_bucket = "unknown"
        if matches(reset, r"[0-9]{1,10}"):
            ahead = int(reset) - int(self._clock())
            reset_bucket = "elapsed" if ahead <= 0 else "minute" if ahead <= 60 else "hour" if ahead <= 3600 else "later"
        retry_seconds = str(int(retry)) if matches(retry, r"[0-9]{1,6}") and int(retry) <= 86400 else "unknown"
        print(f"pointify-regular-historical-http lane={lane} http={error.code} remaining={remaining if remaining is not None else 'unknown'} reset={reset_bucket} retryAfter={retry_seconds}", flush=True)

    def _historical_token(self):
        need(self._historical_allowed or self._historical_contents)
        if self._actions_token is None:
            permissions = {"actions":"read"} if self._historical_allowed else {}
            if self._historical_contents:
                permissions["contents"] = "read"
            key = self._load_key()
            need(type(key) is bytes and 1 <= len(key) <= 8192)
            now = int(self._clock())
            assertion = jwt.encode({"iss": APP_ID, "iat": now - 30, "exp": now + 300}, key, algorithm="RS256")
            req = Request(INSTALL, method="POST", data=canonical({"repository_ids": [REPO_ID], "permissions": permissions}).encode("ascii"), headers={
                "Authorization": "Bearer " + assertion, "Accept": "application/vnd.github+json", "Content-Type": "application/json",
                "X-GitHub-Api-Version": "2026-03-10", "User-Agent": "Pointify-Preview-Gallery-Historical-Read"})
            try:
                with self.open(req, timeout=4) as response:
                    need(response.status == 201 and response.geturl() == INSTALL)
                    payload = response.read(16385)
            except HTTPError as exc:
                self._log_rate_failure("installation", exc)
                raise
            need(0 < len(payload) <= 16384)
            decoded = json.loads(payload, object_pairs_hook=pairs)
            repos = decoded["repositories"]
            token = decoded["token"]
            need(decoded["permissions"] in (permissions, permissions | {"metadata":"read"})
                 and type(repos) is list and len(repos) == 1 and type(repos[0]) is dict
                 and repos[0].get("id") == REPO_ID and repos[0].get("full_name") == REPOSITORY
                 and type(token) is str and INSTALLATION_BEARER.fullmatch(token) is not None)
            self._actions_token = token
        return self._actions_token

    def require_remaining(self, minimum):
        need(type(minimum) is int and minimum > 0)
        if self._historical_contents:
            # Both authenticated lanes share the installation's core quota.
            # Use the latest actual observation, never sum separate counters.
            if (type(self.authenticated_remaining) is not int or self.authenticated_remaining < minimum + 2
                    or type(self.contents_remaining) is not int or type(self.actions_remaining) is not int):
                print("pointify-regular-historical-redrive phase=contents-rate-budget-unavailable", flush=True)
                raise ValueError("unavailable")
            return
        if type(self.remaining) is not int or self.remaining < minimum:
            print("pointify-regular-historical-redrive phase=rate-budget-unavailable", flush=True)
            raise ValueError("unavailable")
        if self._historical_allowed and (type(self.actions_remaining) is not int or self.actions_remaining < 2):
            print("pointify-regular-historical-redrive phase=actions-rate-budget-unavailable", flush=True)
            raise ValueError("unavailable")

    def _observe_lane(self, lane, headers):
        remaining = self._rate(headers)
        if lane == "actions":
            self.actions_remaining = self.authenticated_remaining = remaining
        elif lane == "contents":
            self.contents_remaining = self.authenticated_remaining = remaining
        else:
            self.remaining = remaining

    def get(self, path, *, missing=False, limit=524288):
        actions = path.startswith("/actions/")
        old = "/actions/runs/" + self._actions_run_id
        if actions:
            need(self._historical_allowed and path in (old, old + "/attempts/1/jobs?per_page=100") and not missing)
        contents = self._historical_contents and not actions
        if contents:
            need(path in self._contents_paths)  # no credential fallback or arbitrary URL
            if self._ordinary_contents:
                need(self._bound_files is not None)  # no token before verified native receipt
        lane = "actions" if actions else "contents" if contents else "public"
        url = REPO + path
        headers = {"Accept":"application/vnd.github+json", "X-GitHub-Api-Version":"2026-03-10",
                   "User-Agent":"Pointify-Preview-Gallery-Review", "Cache-Control":"no-store"}
        self._observe_lane(lane, None)
        if actions or contents:
            headers["Authorization"] = "Bearer " + self._historical_token()
        req = Request(url, method="GET", headers=headers)
        try:
            with self.open(req, timeout=4) as reply:
                need(reply.status == 200 and reply.geturl() == url and not reply.headers.get("Link"))
                self._observe_lane(lane, reply.headers)
                self._check_ordinary_budget()
                raw = reply.read(limit+1)
        except HTTPError as exc:
            if missing and exc.code == 404 and exc.geturl() == url:
                self._observe_lane(lane, exc.headers)
                self._check_ordinary_budget()
                return None
            if self._historical_allowed or self._historical_contents:
                self._log_rate_failure(lane, exc)
            raise
        need(0 < len(raw) <= limit)
        return json.loads(raw, object_pairs_hook=pairs)

    def ref(self, branch):
        result = self.get("/git/ref/heads/" + quote(branch, safe="/"))
        need(result["ref"] == "refs/heads/" + branch and result["object"]["type"] == "commit")
        return result["object"]["sha"]

    def commit(self, commit):
        immutable = matches(commit, r"[a-f0-9]{40}")
        if immutable and commit in self._commits:
            return deepcopy(self._commits[commit])
        value = self.get("/commits/"+commit+"?per_page=100")
        if immutable:
            need(type(value) is dict and value.get("sha") == commit and type(value.get("files")) is list)
            self._commits[commit] = deepcopy(value)
        return value

    def file(self, ref, path, *, missing=False):
        immutable = matches(ref, r"[a-f0-9]{40}")
        key = (ref, path)
        if immutable and key in self._files:
            value = self._files[key]
            need(value is not None or missing is True)
            return value
        item = self.get("/contents/"+quote(path,safe="/")+"?ref="+ref, missing=missing)
        if item is None:
            need(missing is True)
            if immutable:
                self._files[key] = None  # only an exact, trusted immutable 404
            return None
        need(type(item) is dict and item["type"] == "file" and item["path"] == path and item["encoding"] == "base64" and
             type(item["size"]) is int and 0 <= item["size"] <= MAX_FILE)
        content = b64decode(item["content"].replace("\n", ""), validate=True)
        need(len(content) == item["size"] and sha1(b"blob "+str(len(content)).encode("ascii")+b"\0"+content).hexdigest() == item["sha"])
        value = item["sha"], content.decode("utf-8")
        if immutable:
            self._files[key] = value
        return value

    def assets(self, release):
        tag = self.get("/releases/tags/community-cursor-library")
        need(tag["id"] == release and tag["tag_name"] == "community-cursor-library" and tag["draft"] is False)
        path = "/releases/"+str(release)+"/assets?per_page=100"
        if self._historical_contents:
            need(type(release) is int and release > 0 and (self._bound_release is None or self._bound_release == release))
            self._bound_release = release
            self._contents_paths.add(path)  # only the exact fixed-tag result, no binary route
        return self.get(path)


def _append_regular(text, table):
    # Byte-for-byte existing current-create writer contract; never rewrite old rows.
    head, tail = "\n## Regular\n", "\n## Expert\n"
    need(type(text) is str and text.endswith("\n") and text.count(tail) == 1 and text.count(head) <= 1)
    if head not in text:
        before, after = text.split(tail)
        return before+head+"\n"+table+"\n"+tail+after
    before, regular = text.split(head)
    regular, after = regular.split(tail)
    if regular.strip() == "No cursors listed in this category yet.":
        regular = "\n"
    else:
        need("No cursors listed in this category yet." not in regular or "<!-- pointify-reviewed-original-trio:start -->" in regular)
        need(regular.endswith("\n"))
        if not regular.endswith("\n\n"):
            regular += "\n"
    return before+head+regular+table+"\n"+tail+after


def _card(stem,title,prefix,owner):
    target = prefix+"cursors/"+stem+".md"
    return "\n".join((f"| **[{title}]({target})** |", "| :---: |",
        f'| <a href="{target}"><img src="{ASSET_URL}{stem}.png" alt="{title} cursor" width="47" height="47"></a> |',
        "| "+owner+" |", f"| [Download]({ASSET_URL}{stem}.pointify) |"))


def _json_text(text):
    return json.loads(text, object_pairs_hook=pairs)


def observe(value, raw, read_native, github):
    wire = value["wire"]
    receipt = read_native(raw)
    need(receipt["event"] == wire["event"] and receipt["locator"] == wire["event"]["wake"])
    metadata = receipt["metadata"]
    alias, stem, title, name = (metadata[key] for key in ("creatorAlias", "stem", "title", "creatorName"))
    need(alias == wire["creatorAlias"] and metadata["publicationId"] == wire["publicationId"] and
         metadata["namePolicy"] == "regular-color-shape-v1" and matches(stem,r"cursor-[a-f0-9]{64}") and
         matches(title,r"[A-Za-z ]{1,40}") and matches(name,NATIVE_NAME.pattern))
    display = name[1:]
    handle = "pixel_otter_0260" if alias == BRIDGE_ALIAS else "creator_"+alias
    need(alias != BRIDGE_ALIAS or display == handle)
    creator = LIBRARY+"/creators/"+handle+"/README.md"
    detail = LIBRARY+"/cursors/"+stem+".md"
    wanted = frozenset((EVENTS,INDEX,LEDGER,detail,creator))
    if isinstance(github, PublicGithub):
        github.bind_historical_files(receipt)
    source, commit, wake = value["source"], value["commit"], wire["event"]["wake"]
    branch = "automation/community-typed-event-"+source+"-"+wake
    need(github.ref("main") == source and github.ref(branch) == commit)
    changed = github.commit(commit)
    need(changed["sha"] == commit and tuple(p["sha"] for p in changed["parents"]) == (source,))
    files = changed["files"]
    need(type(files) is list and len(files)==5 and frozenset(row["filename"] for row in files)==wanted)
    old, new = {}, {}
    for row in files:
        path = row["filename"]
        previous = github.file(source,path,missing=True)
        current = github.file(commit,path)
        need(current is not None and row["sha"] == current[0] and row["status"] == ("added" if previous is None else "modified"))
        old[path] = None if previous is None else previous[1]
        new[path] = current[1]
    need(old[detail] is None and old[INDEX] is not None and old[LEDGER] is not None)
    need(old[creator] is not None or alias != BRIDGE_ALIAS)
    base_creator = old[creator] or f"# {display}\n\n[Back to the full gallery](../../README.md)\n\n## Expert\n\nNo cursors listed in this category yet.\n"
    need(stem not in old[INDEX] and stem not in base_creator and base_creator.startswith(f"# {display}\n"))
    expected_detail = "\n\n".join((f"# {title}", "Type: Regular", f"[{display}](../creators/{handle}/)",
        f'<a href="{ASSET_URL}{stem}.png"><img src="{ASSET_URL}{stem}.png" alt="{title} cursor" width="260"></a>',
        f"[**Download image**]({ASSET_URL}{stem}.png) · [**Download cursor profile**]({ASSET_URL}{stem}.pointify)",
        "[Back to the cursor library](../README.md)"))+"\n"
    need(new[detail]==expected_detail and new[INDEX]==_append_regular(old[INDEX],_card(stem,title,"",f"[{display}](creators/{handle}/)")) and
         new[creator]==_append_regular(base_creator,_card(stem,title,"../../",chr(96)+handle+chr(96))))
    event_record={"wire":wire,"stem":stem,"pngSha256":receipt["pngSha256"],"profileSha256":receipt["profileSha256"],"creatorPath":creator}
    events = _json_text(old[EVENTS]) if old[EVENTS] is not None else {"schema":1,"events":{}}
    need(set(events)=={"schema","events"} and events["schema"]==1 and type(events["events"]) is dict and wake not in events["events"])
    need(_json_text(new[EVENTS]) == {"schema":1,"events":events["events"]|{wake:event_record}})
    previous, current = _json_text(old[LEDGER]), _json_text(new[LEDGER])
    need(set(previous)==set(current)=={"schema","release","assets"} and previous["schema"]==current["schema"]==1 and
         previous["release"]==current["release"] and type(current["release"]) is int and current["release"]>0)
    prior = {r["name"]:r for r in previous["assets"]}
    latest = {r["name"]:r for r in current["assets"]}
    names={stem+".png",stem+".pointify"}
    need(len(prior)==len(previous["assets"]) and len(latest)==len(current["assets"]) and not names&prior.keys() and
         latest.keys()==prior.keys()|names and all(latest[k]==v for k,v in prior.items()))
    assets = github.assets(current["release"])
    for suffix,kind in ((".png","png"),(".pointify","profile")):
        asset=latest[stem+suffix]
        blob=b64decode(receipt[kind+"Base64"], validate=True)
        digest=sha256(blob).hexdigest()
        need(digest==receipt[kind+"Sha256"] and set(asset)=={"id","name","sha256","size"} and asset["sha256"]==digest and asset["size"]==len(blob))
        hits=[a for a in assets if a["name"]==stem+suffix]
        need(len(hits)==1 and hits[0]["id"]==asset["id"] and hits[0]["size"]==len(blob) and hits[0]["digest"]=="sha256:"+digest)
    need(github.ref("main")==source and github.ref(branch)==commit and read_native(raw)==receipt)
    return StageProof(value["runId"],source,commit,wake,stem,alias,REPOSITORY,source,branch,(source,),wanted,True,True,True)


def prove_prewrite_absence(value, raw, read_native, github, *, note=lambda _: None):
    """Fresh exact public absence, independently checked before a failure grant."""
    note("native-receipt")
    receipt = read_native(raw)
    wire, source = value["wire"], value["source"]
    need(receipt["event"] == wire["event"] and receipt["locator"] == wire["event"]["wake"])
    meta = receipt["metadata"]
    stem, alias = meta["stem"], meta["creatorAlias"]
    need(matches(stem, r"cursor-[a-f0-9]{64}") and alias == wire["creatorAlias"])
    names = {stem + ".png", stem + ".pointify"}
    wake = wire["event"]["wake"]
    branch = "automation/community-typed-event-" + source + "-" + wake
    detail = LIBRARY + "/cursors/" + stem + ".md"
    handle = "pixel_otter_0260" if alias == BRIDGE_ALIAS else "creator_" + alias
    creator = LIBRARY + "/creators/" + handle + "/README.md"
    if isinstance(github, PublicGithub):
        github.bind_historical_files(receipt)
    def check():
        note("target-main")
        need(github.ref("main") == source)
        note("target-ref")
        need(github.get("/git/ref/heads/" + quote(branch, safe="/"), missing=True) is None)
        note("target-detail")
        need(github.file(source, detail, missing=True) is None)
        note("target-index")
        need(stem not in github.file(source, INDEX)[1])
        note("target-creator")
        owner = github.file(source, creator, missing=True)
        need(owner is None or stem not in owner[1])
        note("target-events")
        events = github.file(source, EVENTS, missing=True)
        if events is not None:
            records = _json_text(events[1])
            need(set(records) == {"schema", "events"} and records["schema"] == 1
                 and type(records["events"]) is dict and wake not in records["events"])
        note("target-ledger")
        ledger = _json_text(github.file(source, LEDGER)[1])
        need(set(ledger) == {"schema", "release", "assets"} and ledger["schema"] == 1
             and type(ledger["release"]) is int and ledger["release"] > 0
             and type(ledger["assets"]) is list and not names & {r["name"] for r in ledger["assets"]})
        note("target-assets")
        inventory = github.assets(ledger["release"])
        need(type(inventory) is list and not names & {r["name"] for r in inventory})
        return ledger["release"], inventory
    first = check()
    note("native-recheck")
    need(read_native(raw) == receipt)
    second = check()
    note("target-recheck")
    need(second == first)



def prove_historical_prewrite_absence(raw, approved_source, read_native, github, *, note=lambda _: None):
    """One public historical wire; no trusted data from the owner request.

    The old attempt lacks today's phase callback. Require its exact terminal
    public run and job identities plus absence of both old and new candidate
    refs and every target public artifact. Current main must be the explicitly
    reviewed handshake source, distinct from the old pre-handshake source.
    """
    note("wire-pin")
    need(type(raw) is str and raw.isascii() and
         sha256(raw.encode("ascii")).hexdigest() == HISTORICAL_WIRE_SHA256)
    need(matches(approved_source, r"[a-f0-9]{40}") and approved_source != HISTORICAL_SOURCE)
    _decode(raw)
    wire = _json_text(raw)
    old_branch = "automation/community-typed-event-" + HISTORICAL_SOURCE + "-" + wire["event"]["wake"]
    path = "/actions/runs/" + HISTORICAL_RUN_ID
    note("actions-read-scope")
    github.begin_historical_actions(raw, approved_source)
    def old_terminal():
        note("old-run")
        run = github.get(path)
        note("old-run-identity")
        need(type(run) is dict and str(run["id"]) == HISTORICAL_RUN_ID and run["run_number"] == 6 and run["run_attempt"] == 1)
        note("old-run-state")
        need(run["event"] == "workflow_dispatch" and run["status"] == "completed" and run["conclusion"] == "failure")
        note("old-run-source")
        need(run["head_branch"] == "main" and run["head_sha"] == HISTORICAL_SOURCE)
        note("old-run-path")
        need(run["path"] == ".github/workflows/community-cursor-library-event.yml")
        note("old-run-actor")
        need(run["actor"]["id"] == int(ACTOR_ID) and run["actor"]["login"] == "pointify-gallery-events[bot]"
             and run["triggering_actor"]["id"] == int(ACTOR_ID))
        note("old-run-repository")
        need(run["repository"]["id"] == REPO_ID and run["head_repository"]["id"] == REPO_ID)
        note("old-jobs")
        job_report = github.get(path + "/attempts/1/jobs?per_page=100")
        jobs = job_report["jobs"]
        need(type(jobs) is list and 0 < len(jobs) <= 100 and job_report["total_count"] == len(jobs))
        need(all(type(job) is dict and str(job["run_id"]) == HISTORICAL_RUN_ID
                 and job["status"] == "completed" and job["conclusion"] in ("success", "skipped", "failure")
                 for job in jobs))
        failed = [job for job in jobs if job["conclusion"] == "failure"]
        need(len(failed) == 1 and failed[0]["name"] == "stage-and-review-current-regular")
        note("old-main")
        need(github.ref("main") == approved_source)
        note("old-candidate-ref")
        need(github.get("/git/ref/heads/" + quote(old_branch, safe="/"), missing=True) is None)
        return run["id"], run["run_attempt"], tuple(sorted(job["id"] for job in jobs))
    first = old_terminal()
    prove_prewrite_absence({"wire": wire, "source": approved_source}, raw, read_native, github, note=note)
    latest = old_terminal()
    note("old-terminal-recheck")
    need(latest == first)
    note("rate-budget")
    github.require_remaining(HISTORICAL_REMAINING_CORE_READS)
    note("all-preclaim-passed")

    def recheck_after_claim():
        # The complete double absence proof is already finished. After the
        # irreversible claim, confirm the old run remains terminal and both
        # source/ref fences still hold; the new protected writer separately
        # rechecks its live target asset/index/ledger before mutation.
        need(old_terminal() == first)
        branch = "automation/community-typed-event-" + approved_source + "-" + wire["event"]["wake"]
        need(github.get("/git/ref/heads/" + quote(branch, safe="/"), missing=True) is None)
        return True
    return recheck_after_claim


def _triangle_receipt_matches(raw, receipt):
    try:
        _decode(raw)
        wire = _json_text(raw)
        meta = receipt["metadata"]
        return (wire["creatorAlias"] == TRIANGLE_ALIAS and wire["event"]["revision"] == 1
                and wire["event"]["visibility"] == "current" and receipt["event"] == wire["event"]
                and receipt["locator"] == wire["event"]["wake"] and meta["creatorAlias"] == TRIANGLE_ALIAS
                and meta["publicationId"] == wire["publicationId"] and meta["stem"] == TRIANGLE_STEM
                and meta["namePolicy"] == "regular-color-shape-v1"
                and receipt["pngSha256"] == TRIANGLE_PNG and receipt["profileSha256"] == TRIANGLE_PROFILE
                and sha256(b64decode(receipt["pngBase64"], validate=True)).hexdigest() == TRIANGLE_PNG
                and sha256(b64decode(receipt["profileBase64"], validate=True)).hexdigest() == TRIANGLE_PROFILE)
    except Exception:
        return False


def prove_triangle_begin_failure_absence(raw, approved_source, read_native, github, *, note=lambda _: None):
    """Exact terminal Run7 before begun, separately approved frozen main only."""
    note("triangle-native")
    need(approved_source == TRIANGLE_SOURCE)
    receipt = read_native(raw)
    need(_triangle_receipt_matches(raw, receipt))
    wire = _json_text(raw)
    path = "/actions/runs/" + TRIANGLE_RUN_ID
    branch = "automation/community-typed-event-" + approved_source + "-" + wire["event"]["wake"]
    github.begin_triangle_actions(raw, approved_source, receipt)
    def old_terminal():
        note("triangle-old-run")
        run = github.get(path)
        need(type(run) is dict and str(run["id"]) == TRIANGLE_RUN_ID and run["run_number"] == 7
             and run["run_attempt"] == 1 and run["event"] == "workflow_dispatch"
             and run["status"] == "completed" and run["conclusion"] == "failure"
             and run["head_branch"] == "main" and run["head_sha"] == TRIANGLE_SOURCE
             and run["path"] == ".github/workflows/community-cursor-library-event.yml"
             and run["actor"]["id"] == int(ACTOR_ID) and run["actor"]["login"] == "pointify-gallery-events[bot]"
             and run["triggering_actor"]["id"] == int(ACTOR_ID)
             and run["repository"]["id"] == REPO_ID and run["head_repository"]["id"] == REPO_ID)
        note("triangle-old-jobs")
        report = github.get(path + "/attempts/1/jobs?per_page=100")
        jobs = report["jobs"]
        expected = {"prove-dispatch": (160443212786, "success"),
                    "stage-and-review-current-regular": (160443569066, "failure"),
                    "stage-public-gallery": (160443569788, "skipped"),
                    "plan-typed-regular-candidate": (160443570899, "skipped")}
        need(type(jobs) is list and len(jobs) == report["total_count"] == len(expected)
             and all(type(job) is dict and str(job["run_id"]) == TRIANGLE_RUN_ID and job["status"] == "completed" for job in jobs)
             and {job["name"]: (job["id"], job["conclusion"]) for job in jobs} == expected)
        need(github.ref("main") == approved_source
             and github.get("/git/ref/heads/" + quote(branch, safe="/"), missing=True) is None)
        return run["id"], run["run_attempt"], tuple(sorted(job["id"] for job in jobs))
    first = old_terminal()
    def exact_native(candidate):
        value = read_native(candidate)
        need(candidate == raw and value == receipt and _triangle_receipt_matches(candidate, value))
        return value
    # The existing independent two-pass target absence covers every exact artifact,
    # index, creator, detail, event ledger and candidate ref; no write or token scope change.
    prove_prewrite_absence({"wire":wire, "source":approved_source}, raw, exact_native, github, note=note)
    need(old_terminal() == first)
    github.require_remaining(HISTORICAL_REMAINING_CORE_READS)
    note("triangle-all-preclaim-passed")
    def recheck_after_claim():
        need(old_terminal() == first)
        return True
    return recheck_after_claim


def prove_diamond_begin_failure_absence(raw, approved_source, read_native, github, *, note=lambda _: None, diagnostic=False):
    """Terminal Run9 before mutation grant; independently prove exact public absence."""
    note("wire-pin")
    need(diamond_exact_wire(raw) and matches(approved_source, r"[a-f0-9]{40}")
         and approved_source != DIAMOND_SOURCE)
    note("native-receipt")
    receipt = read_native(raw)
    wire = _json_text(raw)
    path = "/actions/runs/" + DIAMOND_RUN_ID
    old_branch = "automation/community-typed-event-" + DIAMOND_SOURCE + "-" + wire["event"]["wake"]
    new_branch = "automation/community-typed-event-" + approved_source + "-" + wire["event"]["wake"]
    note("actions-read-scope")
    if diagnostic is True:
        github.begin_diamond_actions(raw, approved_source, receipt, diagnostic=True)
    else:
        need(diagnostic is False)
        github.begin_diamond_actions(raw, approved_source, receipt)
    def old_terminal():
        note("diamond-old-run")
        run = github.get(path)
        note("old-run-identity")
        need(type(run) is dict and str(run["id"]) == DIAMOND_RUN_ID and run["run_number"] == 9
             and run["run_attempt"] == 1 and run["event"] == "workflow_dispatch")
        note("old-run-state")
        need(run["status"] == "completed" and run["conclusion"] == "failure")
        note("old-run-source")
        need(run["head_branch"] == "main" and run["head_sha"] == DIAMOND_SOURCE)
        note("old-run-path")
        need(run["path"] == ".github/workflows/community-cursor-library-event.yml")
        note("old-run-actor")
        need(run["actor"]["id"] == int(ACTOR_ID) and run["actor"]["login"] == "pointify-gallery-events[bot]"
             and run["triggering_actor"]["id"] == int(ACTOR_ID))
        note("old-run-repository")
        need(run["repository"]["id"] == REPO_ID and run["head_repository"]["id"] == REPO_ID)
        note("diamond-old-jobs")
        report = github.get(path + "/attempts/1/jobs?per_page=100")
        jobs = report["jobs"]
        expected = {"prove-dispatch": (161197260706, "success"),
                    "stage-and-review-current-regular": (161197398312, "failure"),
                    "stage-public-gallery": (161197399627, "skipped"),
                    "plan-typed-regular-candidate": (161197400132, "skipped")}
        need(type(jobs) is list and len(jobs) == report["total_count"] == len(expected)
             and all(type(job) is dict and str(job["run_id"]) == DIAMOND_RUN_ID and job["status"] == "completed" for job in jobs)
             and {job["name"]: (job["id"], job["conclusion"]) for job in jobs} == expected)
        note("old-main")
        need(github.ref("main") == approved_source)
        for label, branch in (("old-candidate-ref", old_branch), ("diamond-new-ref", new_branch)):
            note(label)
            need(github.get("/git/ref/heads/" + quote(branch, safe="/"), missing=True) is None)
        return run["id"], run["run_attempt"], tuple(sorted(job["id"] for job in jobs))
    first = old_terminal()
    def exact_native(candidate):
        value = read_native(candidate)
        need(candidate == raw and value == receipt and diamond_exact_wire(candidate))
        return value
    prove_prewrite_absence({"wire": wire, "source": approved_source}, raw, exact_native, github, note=note)
    need(old_terminal() == first)
    note("rate-budget")
    github.require_remaining(HISTORICAL_REMAINING_CORE_READS + 2)
    note("diamond-all-preclaim-passed")
    def recheck_after_claim():
        need(old_terminal() == first and exact_native(raw) == receipt)
        return True
    return recheck_after_claim


def make_current_review_receiver(db_factory, jwks, *, enabled=False, github=None, native=None,
                                 create=create_normal_review, record=record_verified_workflow_phase,
                                 authorize_review=verify_review_mutation_grant, write_db_factory=None,
                                 authorize_prewrite=verify_prewrite_failure_grant):
    def app(env,start):
        if enabled is not True or env.get("PATH_INFO")!=ROUTE:
            return _reply(start,"404 Not Found",{"status":"not_found"})
        try:
            value,raw=_request(env)
        except Exception:
            return _reply(start,"400 Bad Request",{"status":"invalid_request"})
        if not _verify(env.get("HTTP_AUTHORIZATION"),jwks,audience=EVENT_WRITER_AUDIENCE,
                       required=_claims(value),allow_github_x5t=True):
            return _reply(start,"403 Forbidden",{"status":"forbidden"})
        def read_native(wire):
            with gallery_deadline_scope(monotonic()+40):
                return _result(receive_current(db_factory(),wire,enabled=True))
        try:
            reader=github or PublicGithub()
            if "phase" in value:
                phase = value["phase"]
                if phase == "prewrite_failed":
                    if isinstance(reader, PublicGithub):
                        def verify_failure():
                            with gallery_deadline_scope(monotonic()+40):
                                return authorize_prewrite(db_factory(), raw, value["source"], value["runId"])
                        reader.begin_prewrite_absence(value, raw, verify_failure)
                    prove_prewrite_absence(value, raw, native or read_native, reader)
                # The authorized phase recorder performs its own exact CAS write.
                # gallery_deadline_scope admits only read-only transactions;
                # applying it here prevents even readWrite beginTransaction.
                need(callable(write_db_factory))
                need(record(write_db_factory(raw), raw, value["source"], value["runId"], phase) is True)
                return _reply(start,"200 OK",{"status":"recorded"})
            with gallery_deadline_scope(monotonic()+40):
                need(authorize_review(db_factory(), raw, value["source"], value["runId"]) is True)
            if isinstance(reader, PublicGithub):
                reader.begin_current_review(value, raw)
            number=create(lambda:observe(value,raw,native or read_native,reader),enabled=True)
            need(type(number) is int and number>0)
        except Exception:
            return _reply(start,"503 Service Unavailable",{"status":"unavailable"})
        return _reply(start,"200 OK",{"status":"review_created","number":number})
    return app
