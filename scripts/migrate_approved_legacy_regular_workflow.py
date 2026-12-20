"""Invoke only the separately authorized, fixed legacy Regular migration."""
import json
import os
from time import monotonic
from urllib.request import ProxyHandler, Request, build_opener

from firebase_gallery_catalog import Unavailable
from prepare_regular_gallery_workflow import REF, REPO, REPO_ID, _mint_job_token
from regular_render_gallery_preflight import ORIGIN, _NoRedirect, _TOKEN, _pairs

AUDIENCE = "urn:pointify:render:preview:legacy-regular-migration:v1"
ENDPOINT = ORIGIN + "/api/expert/v2/gallery/legacy-regular-migration"
WORKFLOW_REF = REPO + "/.github/workflows/community-legacy-regular-migration.yml@" + REF
_EXPECTED = {
    "GITHUB_REPOSITORY": REPO, "GITHUB_REPOSITORY_ID": REPO_ID, "GITHUB_REF": REF,
    "GITHUB_WORKFLOW_REF": WORKFLOW_REF, "GITHUB_EVENT_NAME": "workflow_dispatch",
    "RUNNER_ENVIRONMENT": "github-hosted",
}
_MAX_RESPONSE = 256
_SOCKET_SECONDS = 85
_RESPONSE_SECONDS = 100


def migrate_once_from_workflow(env):
    if any(env.get(key) != value for key, value in _EXPECTED.items()):
        raise Unavailable()
    try:
        token = _mint_job_token(env, AUDIENCE)
        if type(token) is not str or not 1 <= len(token) <= 8192 or not _TOKEN.fullmatch(token):
            raise Unavailable()
        request = Request(ENDPOINT, method="POST", data=b"{}", headers={
            "Authorization": "Bearer " + token, "Content-Type": "application/json",
            "Accept": "application/json", "Cache-Control": "no-store",
        })
        deadline = monotonic() + _RESPONSE_SECONDS
        with build_opener(ProxyHandler({}), _NoRedirect()).open(request, timeout=_SOCKET_SECONDS) as reply:
            length = reply.headers.get("Content-Length")
            if (reply.status != 200 or reply.geturl() != ENDPOINT
                    or reply.headers.get_content_type() != "application/json" or reply.headers.get("Content-Encoding")
                    or type(length) is not str or not length.isascii() or not length.isdecimal()
                    or len(length) > 3 or not 1 <= int(length) <= _MAX_RESPONSE):
                raise Unavailable()
            result = bytearray()
            while len(result) <= int(length):
                if monotonic() >= deadline:
                    raise Unavailable()
                chunk = reply.read1(int(length) + 1 - len(result))
                if monotonic() >= deadline:
                    raise Unavailable()
                if not chunk:
                    break
                result.extend(chunk)
            if len(result) != int(length):
                raise Unavailable()
        value = json.loads(result, object_pairs_hook=_pairs)
        if (type(value) is not dict or value.keys() != {"schema", "migrated"}
                or type(value["schema"]) is not int or value["schema"] != 1
                or type(value["migrated"]) is not int or value["migrated"] not in (0, 3)):
            raise Unavailable()
        return value["migrated"]
    except Exception:
        # A lost response cannot prove no write. Never retry this POST implicitly.
        raise Unavailable() from None


def main(env):
    try:
        migrated = migrate_once_from_workflow(env)
    except Unavailable:
        raise SystemExit("Legacy Regular migration was not verified. No automatic retry was attempted.") from None
    print(f"Legacy Regular migration verified. Migrated: {migrated}.")


if __name__ == "__main__":
    main(os.environ)
