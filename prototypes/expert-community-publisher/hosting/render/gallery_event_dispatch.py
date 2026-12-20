"""Fixed, server-only GitHub wake for the existing Render Preview gateway."""
import json
import logging
import re
from threading import BoundedSemaphore, Thread
from urllib.request import HTTPRedirectHandler, Request, build_opener

URL = ("https://api.github.com/repos/alroy214/Pointify/actions/workflows/"
       "community-gallery-hourly.yml/dispatches")


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def make_gallery_wake(token, *, open_request=None):
    if not isinstance(token, str) or not re.fullmatch(r"[A-Za-z0-9_]{20,256}", token):
        raise ValueError("missing or invalid Gallery Actions credential")
    opener = open_request or build_opener(NoRedirect()).open
    early_slot = BoundedSemaphore(1)

    def send(operation):
        try:
            request = Request(URL, method="POST", headers={
                "Authorization": "Bearer " + token,
                "Accept": "application/vnd.github+json",
                "Content-Type": "application/json",
            }, data=json.dumps({"ref": "main", "inputs": {"gallery_operation": operation}}).encode("ascii"))
            with opener(request, timeout=4) as response:
                if response.status in (200, 204):
                    return
        except Exception:
            pass
        # Never log endpoint responses, the authorization header, or IDs.
        logging.warning("Pointify gallery wake not acknowledged")

    def wake(operation, *, early):
        if not isinstance(operation, str) or not re.fullmatch(r"[a-f0-9]{64}", operation):
            return
        if not early:
            send(operation)
            return
        if not early_slot.acquire(blocking=False):
            return

        def in_parallel():
            try:
                send(operation)
            finally:
                early_slot.release()

        try:
            Thread(target=in_parallel, daemon=True).start()
        except RuntimeError:
            early_slot.release()

    return wake
