"""Bounded typed wake for the reviewed Regular repository workflow; not a delivery receipt."""
import json
import re
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

WORKFLOW = ("https://api.github.com/repos/alroy214/Pointify/actions/workflows/"
            "community-gallery-hourly.yml/dispatches")
STABLE = re.compile(r"[a-f0-9]{64}")
TOKEN = re.compile(r"[A-Za-z0-9_]{20,256}")


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def make_regular_gallery_dispatch(credential, *, open_request=None, event_kind="regular"):
    """The caller supplies a repository-scoped Actions-write credential only after receiver review."""
    if not callable(credential) or event_kind not in ("regular", "expert-event"):
        raise ValueError("missing credential supplier")
    sender = open_request or build_opener(ProxyHandler({}), _NoRedirect()).open

    def dispatch(event):
        if (type(event) is not dict or set(event) != {"kind", "stableId"} or event["kind"] != event_kind
                or type(event["stableId"]) is not str or STABLE.fullmatch(event["stableId"]) is None):
            return False
        try:
            token = credential()
            if type(token) is not str or TOKEN.fullmatch(token) is None:
                return False
            request = Request(
                WORKFLOW,
                data=json.dumps({"ref": "main", "inputs": {"gallery_kind": event_kind,
                                                         "gallery_operation": event["stableId"]}},
                                separators=(",", ":")).encode("ascii"),
                headers={"Authorization": "Bearer " + token, "Accept": "application/vnd.github+json",
                         "Content-Type": "application/json", "X-GitHub-Api-Version": "2026-03-10",
                         "User-Agent": "Pointify-Preview-Regular-Gallery"},
                method="POST",
            )
            with sender(request, timeout=4) as response:
                return response.status in (200, 204)
        except Exception:
            # No retry here: a transport failure cannot establish whether GitHub queued the wake.
            # Do not log request, credential, response, run URL or selector.
            return False

    return dispatch
