"""Fixed top-three snapshot client and ephemeral review staging; no publisher invocation."""
from base64 import b64decode, b64encode
from datetime import datetime
from hashlib import sha256
import json
import os
from pathlib import Path
import re
from tempfile import TemporaryDirectory
from time import monotonic
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener

from firebase_gallery_catalog import Unavailable
from prepare_regular_gallery_workflow import (
    REPO, REPO_ID, REF, WORKFLOW_REF, OidcReadUnavailable, _mint_job_token, _open_private,
)
from publish_github_gallery import publish, validate_bundle
from regular_render_gallery_preflight import ORIGIN, _NoRedirect, _TOKEN, _hex, _pairs
from stage_firebase_gallery import ASSETS, BEGIN, END, approved_public_catalog_title, mini_creator_cells, stage

ENDPOINT = ORIGIN + "/api/expert/v2/gallery/top-three-snapshot"
AUDIENCE = "urn:pointify:render:preview:gallery-top-three:v1"
PNG_MAX, PROFILE_MAX = 262_144, 360_000
BODY_MAX = 3 * 4 * (((PNG_MAX + 2) // 3) + ((PROFILE_MAX + 2) // 3)) + 4096
SECONDS = 45
STEM = re.compile(r"cursor-[a-f0-9]{64}")
STAMP = re.compile(r"([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})\.([0-9]{9})Z")
COLUMNS = {"kind", "stem", "caption", "publishedAt", "pngSha256", "profileSha256", "pngBase64", "profileBase64"}


def _workflow_token(env):
    required = {
        "GITHUB_REPOSITORY": REPO, "GITHUB_REPOSITORY_ID": REPO_ID, "GITHUB_REF": REF,
        "GITHUB_WORKFLOW_REF": WORKFLOW_REF, "GITHUB_EVENT_NAME": "workflow_dispatch",
        "RUNNER_ENVIRONMENT": "github-hosted",
    }
    if any(env.get(field) != value for field, value in required.items()):
        raise OidcReadUnavailable("job-scope")
    # Environment/subject authority is checked in Render's signed JWT verifier, not by caller input.
    return _mint_job_token(env, AUDIENCE)


def _fetch(env):
    token = _workflow_token(env)
    if type(token) is not str or len(token) > 8192 or not _TOKEN.fullmatch(token):
        raise OidcReadUnavailable("oidc-jwt-rejected")
    req = Request(ENDPOINT, data=b"{}", method="POST", headers={
        "Authorization": "Bearer " + token, "Content-Type": "application/json",
        "Accept": "application/json", "Cache-Control": "no-store",
    })
    deadline = monotonic() + SECONDS
    phase = "render-transport"
    try:
        with build_opener(ProxyHandler({}), _NoRedirect()).open(req, timeout=SECONDS) as reply:
            phase = "render-response"
            if (reply.status != 200 or reply.geturl() != ENDPOINT or reply.headers.get_content_type() != "application/json"
                    or reply.headers.get("Content-Encoding")):
                raise Unavailable()
            body = bytearray()
            while True:
                chunk = reply.read1(min(64 * 1024, BODY_MAX + 1 - len(body)))
                if monotonic() >= deadline:
                    raise Unavailable()
                if not chunk:
                    break
                body.extend(chunk)
                if len(body) > BODY_MAX:
                    raise Unavailable()
        return json.loads(body, object_pairs_hook=_pairs)
    except HTTPError as error:
        raise OidcReadUnavailable("render-authorization" if error.code in (401, 403) else phase) from None
    except Exception:
        raise OidcReadUnavailable(phase) from None


def _media(value, checksum, max_bytes):
    if (type(value) is not str or not 1 <= len(value) <= 4 * ((max_bytes + 2) // 3)
            or not _hex(checksum)):
        raise Unavailable()
    blob = b64decode(value, validate=True)
    if (not 1 <= len(blob) <= max_bytes or b64encode(blob).decode("ascii") != value
            or sha256(blob).hexdigest() != checksum):
        raise Unavailable()
    return blob


def _snapshot(value):
    if (type(value) is not dict or set(value) != {"schema", "proof", "items"}
            or type(value["schema"]) is not int or value["schema"] != 1
            or not _hex(value["proof"]) or type(value["items"]) is not list or len(value["items"]) > 3):
        raise Unavailable()
    rows, names = [], set()
    last = None
    for item in value["items"]:
        if type(item) is not dict or set(item) != COLUMNS:
            raise Unavailable()
        kind, stem, caption, published = (item[key] for key in ("kind", "stem", "caption", "publishedAt"))
        date = STAMP.fullmatch(published) if type(published) is str else None
        if (not approved_public_catalog_title(kind, caption)
                or type(stem) is not str or not STEM.fullmatch(stem) or stem in names or date is None):
            raise Unavailable()
        datetime.fromisoformat(date[1] + "+00:00")
        if last is not None and (published, kind) > last:
            raise Unavailable()
        last = (published, kind)
        png = _media(item["pngBase64"], item["pngSha256"], PNG_MAX)
        profile = _media(item["profileBase64"], item["profileSha256"], PROFILE_MAX)
        if not png.startswith(b"\x89PNG\r\n\x1a\n") or type(json.loads(profile, object_pairs_hook=_pairs)) is not dict:
            raise Unavailable()
        names.add(stem)
        rows.append((stem, caption, published, png, profile))
    return value["proof"], rows


def _files(readme, rows):
    stage(readme, [])  # Require exact existing managed markers and featured inventory.
    prefix, rest = readme.split(BEGIN, 1)
    _, suffix = rest.split(END, 1)
    files, headings, images, links = {}, [], [], []
    for stem, title, _, png, profile in rows:
        files[stem + ".png"], files[stem + ".pointify"] = png, profile
        headings.append(f"**{title}**")
        images.append(f'<img src="{ASSETS}{stem}.png" alt="{title} cursor" width="59">')
        links.append(f"[Download]({ASSETS}{stem}.pointify)")
    lines = ["", "### Latest from the Community", ""]
    if rows:
        credits = mini_creator_cells([stem for stem, *_ in rows])
        table = [headings, [":---:"] * len(rows), images]
        if any(credits):
            table.append(credits)
        lines.extend("| " + " | ".join(row) + " |" for row in (*table, links))
    else:
        lines.append("No public Community cursors are available right now.")
    return files | {"README.md": (prefix + BEGIN + "\n".join(lines) + "\n" + END + suffix).encode("utf-8")}


def _stage_current_catalog(readme, env, review):
    """Keep candidate bytes and the live recheck inside one synchronous scope."""
    phase = "snapshot-invalid"
    try:
        initial = _snapshot(_fetch(env))
        phase = "review-staging"
        files = _files(readme, initial[1])
        with TemporaryDirectory(prefix="pointify-top-three-review-", dir=env["RUNNER_TEMP"]) as directory:
            folder = Path(directory)
            for name, payload in files.items():
                with open(folder / name, "xb", opener=_open_private) as output:
                    output.write(payload)
            _, verified = validate_bundle(folder)
            if verified != {name: blob for name, blob in files.items() if name != "README.md"}:
                raise Unavailable()
            # Re-read after staging, before calling review; never turn missing into empty.
            def require_current():
                latest = _fetch(env)
                try:
                    current = _snapshot(latest)
                except Exception:
                    raise OidcReadUnavailable("snapshot-invalid") from None
                if current != initial:
                    raise OidcReadUnavailable("snapshot-changed")

            require_current()
            review(folder, initial[0], require_current)
    except OidcReadUnavailable:
        raise
    except Exception:
        raise OidcReadUnavailable(phase) from None


def stage_current_catalog(readme, env, review):
    """Use the bundle only inside a trusted review callback."""
    _stage_current_catalog(readme, env, lambda folder, proof, _guard: review(folder, proof))



def publish_current_catalog(readme, env, client):
    """Trusted caller must serialize runs and supply a scoped, authorized writer.

    Each write phase rechecks the authoritative snapshot. This is not an atomic
    transaction across Firestore and GitHub. An already-uploaded asset is not
    deleted to compensate for a later mismatch: a separate fresh, protected
    reconciliation must validate which assets are still referenced.
    """
    def apply(folder, _proof, require_current):
        block, assets = validate_bundle(folder)
        publish(client, block, assets, require_current=require_current)

    _stage_current_catalog(readme, env, apply)
