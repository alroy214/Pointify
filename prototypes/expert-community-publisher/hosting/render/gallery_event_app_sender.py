"""Exact Preview GitHub App wake sender for committed gallery changes."""
import json
import os
import re
from pathlib import Path
from time import time
from urllib.request import ProxyHandler, Request, build_opener

import jwt
from urllib.error import HTTPError

from regular_gallery_dispatch import STABLE, _NoRedirect

INSTALLATION_BEARER = re.compile(r"ghs_[A-Za-z0-9_.-]{16,4092}")

APP_ID = "6319485"
INSTALLATION_ID = "195435981"
ACTOR_ID = "371642217"
REPO_ID = 1485379041
REPOSITORY = "alroy214/Pointify"
KEY = Path("/etc/secrets/pointify-gallery-events.pem")
FLAG = "POINTIFY_RENDER_GALLERY_EVENT_APP_SENDER_V1"
SCOPE = {
    "RENDER": "true",
    "RENDER_SERVICE_ID": "srv-dcdmtdnlot8c73926ue0",
    "RENDER_EXTERNAL_URL": "https://pointify-expert-preview-backup.onrender.com",
}
API = "https://api.github.com"
INSTALL = API + "/app/installations/" + INSTALLATION_ID + "/access_tokens"
DISPATCH = API + "/repos/" + REPOSITORY + "/actions/workflows/community-cursor-library-event.yml/dispatches"


def _log_gallery_event_phase(phase, status=None):
    if phase not in ("key-file", "app-assertion", "installation-token", "installation-response",
                     "installation-permissions", "installation-repository",
                     "installation-bearer-syntax", "workflow-dispatch"):
        return
    code = str(status) if type(status) is int and 100 <= status <= 599 else "none"
    try:
        print("pointify-gallery-app-delivery phase=" + phase + " http=" + code, flush=True)
    except Exception:
        pass


def configured_gallery_event_sender(env=None, *, preview_enabled=False):
    env = os.environ if env is None else env
    if (preview_enabled is not True or env.get(FLAG) != "1"
            or any(env.get(key) != value for key, value in SCOPE.items())):
        return None
    return make_gallery_event_sender(diagnostic=_log_gallery_event_phase)


def make_gallery_event_sender(*, open_request=None, load_key=None, clock=time, diagnostic=None, exact_regular=False):
    transport = open_request or build_opener(ProxyHandler({}), _NoRedirect()).open

    def post(url, bearer, data):
        return transport(Request(url, data=json.dumps(data, separators=(",", ":")).encode("ascii"),
                                 method="POST", headers={
                                     "Authorization": "Bearer " + bearer,
                                     "Accept": "application/vnd.github+json",
                                     "Content-Type": "application/json",
                                     "X-GitHub-Api-Version": "2026-03-10",
                                     "User-Agent": "Pointify-Preview-Gallery-Event",
                                 }), timeout=4)

    def read_key():
        with KEY.open("rb") as file:
            return file.read(8193)

    def report(phase, status=None):
        if diagnostic is not None:
            diagnostic(phase, status)

    def send(event):
        # Exact mode is internal-only and never accepts a caller-supplied wire or stable selector.
        if exact_regular is True:
            from regular_event_v2_adapter import RegularEvent, _decode
            try:
                if type(event) is not RegularEvent:
                    return False
                inputs = event.dispatch_inputs()
                _decode(inputs["event"])
            except Exception:
                return False
        else:
            if (type(event) is not dict or set(event) != {"kind", "stableId"}
                    or event["kind"] not in ("regular", "expert-event") or type(event["stableId"]) is not str
                    or not STABLE.fullmatch(event["stableId"])):
                return False
            inputs = {"wake": event["stableId"]}
        phase = "key-file"
        try:
            key = (load_key or read_key)()
            if type(key) is not bytes or not 1 <= len(key) <= 8192:
                report(phase)
                return False
            phase = "app-assertion"
            now = int(clock())
            assertion = jwt.encode({"iss": APP_ID, "iat": now - 30, "exp": now + 300}, key, algorithm="RS256")
            phase = "installation-token"
            with post(INSTALL, assertion, {"repository_ids": [REPO_ID], "permissions": {"actions": "write"}}) as response:
                if response.status != 201 or response.geturl() != INSTALL:
                    report(phase, response.status)
                    return False
                body = response.read(16385)
            phase = "installation-response"
            if not 1 <= len(body) <= 16384:
                report(phase)
                return False
            decoded = json.loads(body)
            repos = decoded["repositories"]
            if decoded["permissions"] not in ({"actions": "write"}, {"actions": "write", "metadata": "read"}):
                report("installation-permissions")
                return False
            if (type(repos) is not list or len(repos) != 1 or type(repos[0]) is not dict
                    or repos[0].get("id") != REPO_ID or repos[0].get("full_name") != REPOSITORY):
                report("installation-repository")
                return False
            token = decoded["token"]
            # Current GitHub installation credentials are opaque, may contain
            # JWT separators, and are longer than the legacy random string.
            # Restrict header syntax only; never inspect or validate their claims.
            if type(token) is not str or INSTALLATION_BEARER.fullmatch(token) is None:
                report("installation-bearer-syntax")
                return False
            phase = "workflow-dispatch"
            with post(DISPATCH, token, {"ref": "main", "inputs": inputs}) as response:
                accepted = response.geturl() == DISPATCH and response.status in (200, 204)
                if not accepted:
                    report(phase, response.status)
                return accepted
        except HTTPError as error:
            report(phase, error.code)
            return False
        except Exception:
            # Never retry or include exception text, URLs, credentials or wake selectors.
            report(phase)
            return False

    return send


def _operator_proof(env, now):
    """No customer event, database access, public endpoint, or gallery write."""
    import hashlib

    if env.get("POINTIFY_RENDER_GALLERY_APP_PROOF_ONCE") != "1":
        return None
    revision = env.get("RENDER_GIT_COMMIT", "")
    deadline = env.get("POINTIFY_RENDER_GALLERY_APP_PROOF_UNTIL", "")
    if (not re.fullmatch(r"[a-f0-9]{40}", revision)
            or revision != env.get("POINTIFY_RENDER_GALLERY_APP_PROOF_COMMIT")
            or not re.fullmatch(r"[0-9]{10}", deadline)
            or not now <= int(deadline) <= now + 900
            or env.get("GOOGLE_CLOUD_PROJECT") != "pointify-community-preview"
            or env.get("FIRESTORE_EMULATOR_HOST") or env.get("FIREBASE_AUTH_EMULATOR_HOST")
            or any(env.get(name) != value for name, value in SCOPE.items())):
        return None
    wake = hashlib.sha256(("pointify-gallery-app-transport-proof:" + revision).encode("ascii")).hexdigest()
    def diagnose(phase, status):
        code = str(status) if type(status) is int and 100 <= status <= 599 else "none"
        print(f"pointify-gallery-app-transport-phase {phase} http={code}", flush=True)

    return make_gallery_event_sender(diagnostic=diagnose)({"kind": "regular", "stableId": wake})


if __name__ == "__main__":
    result = _operator_proof(os.environ, int(time()))
    if result is not None:
        print("pointify-gallery-app-transport-proof " + ("accepted" if result else "unavailable"), flush=True)
