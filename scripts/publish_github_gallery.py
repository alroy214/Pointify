"""Reconcile only the dedicated Pointify gallery release and README block."""
import argparse
from base64 import b64decode, b64encode
from hashlib import sha1, sha256
import json
import os
from pathlib import Path
import re
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, Request, build_opener

from stage_github_gallery import ASSETS
from stage_firebase_gallery import BEGIN, END

REPO = "alroy214/Pointify"
TAG = "community-gallery"
TITLE = "Community gallery assets"
CANDIDATE_BRANCH = "automation/community-gallery-candidate"
CANDIDATE_PATH = "gallery-update.json"
BODY = "Managed assets for the README community gallery. This is not an app release."
ASSET = re.compile(r"cursor-[a-f0-9]{64}\.(?:pointify|png|svg)")
FEATURED_BLOBS = {
    "featured-neon-edge.svg": "17c5fd7601ff682867513839df189b64697add1e",
    "featured-amethyst.svg": "4a286b64ca4e3479ffa479f61763affcb5b4c435",
    "featured-phantom.svg": "c5aa727d0b9cffc80c98ca3e3e469f10fdf2ca12",
    "featured-neon-edge.pointify": "dd1b1bacc1dd7a2b4e0fe498c595696c7fcd5b42",
    "featured-amethyst.pointify": "5551cfd11d3ebbc473a5a6284a41292a90ba9553",
    "featured-phantom.pointify": "a8b9463bcb4a4efcffd88096bd4012e0ac9b70d5",
}
MAX_ASSET_BYTES = 2_000_000
ROOT = "https://api.github.com/repos/" + REPO
UPLOAD_ROOT = "https://uploads.github.com/repos/" + REPO
TYPES = {"pointify": "application/octet-stream", "png": "image/png", "svg": "image/svg+xml"}


class Halt(Exception):
    pass


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def split(text):
    if text.count(BEGIN) != 1 or text.count(END) != 1:
        raise Halt("README marker check failed")
    prefix, rest = text.split(BEGIN, 1)
    if END not in rest:
        raise Halt("README marker order wrong")
    block, suffix = rest.split(END, 1)
    return prefix, block, suffix


def validate_bundle(directory):
    paths = list(directory.iterdir())
    if not 1 <= len(paths) <= 7 or any(p.is_symlink() or not p.is_file() for p in paths):
        raise Halt("invalid file bundle")
    staged = (directory / "README.md").read_text(encoding="utf-8")
    _, block, _ = split(staged)
    names = [p for p in paths if p.name != "README.md"]
    if any(not ASSET.fullmatch(p.name) or not 0 < p.stat().st_size <= MAX_ASSET_BYTES for p in names):
        raise Halt("invalid generated asset")
    references = re.findall(re.escape(ASSETS) + r"([^\s\x22)<>]+)", block)
    if len(references) != len(names) or set(references) != {p.name for p in names}:
        raise Halt("asset references do not match the generated section")
    pairs = {}
    for p in names:
        stem, ext = p.name.rsplit(".", 1)
        pairs.setdefault(stem, set()).add(ext)
    if len(pairs) > 3 or any(exts not in ({"pointify", "png"}, {"pointify", "svg"}) for exts in pairs.values()):
        raise Halt("each cursor needs exactly one image and one download")
    return block, {p.name: p.read_bytes() for p in names}


class GitHub:
    def __init__(self, token, commit):
        if not re.fullmatch(r"[a-f0-9]{40}", commit):
            raise Halt("missing exact source commit")
        self.commit = commit
        self.token = token
        self.http = build_opener(NoRedirect())

    def call(self, method, path, *, data=None, raw=False, upload=False, content_type="application/json"):
        if data is not None and not raw:
            data = json.dumps(data).encode()
        url = (UPLOAD_ROOT if upload else ROOT) + path
        req = Request(url, data=data, method=method, headers={
            "Authorization": "Bearer " + self.token, "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28", "Content-Type": content_type,
        })
        try:
            with self.http.open(req, timeout=20) as response:
                payload = response.read(2_000_001)
        except HTTPError as error:
            if method == "GET" and error.code == 404 and path in (
                    "/releases/tags/" + TAG,
                    f"/contents/{CANDIDATE_PATH}?ref={CANDIDATE_BRANCH}"):
                return None
            raise Halt(f"GitHub {method} failed with HTTP {error.code}") from None
        if len(payload) > 2_000_000:
            raise Halt("GitHub response exceeds limit")
        return json.loads(payload) if payload else None

    def release(self, *, create):
        rel = self.call("GET", "/releases/tags/" + TAG)
        if rel is None and create:
            rel = self.call("POST", "/releases", data={
                "tag_name": TAG, "target_commitish": self.commit, "name": TITLE, "body": BODY,
                "prerelease": True, "make_latest": "false", "generate_release_notes": False,
            })
        if rel is None and not create:
            return None
        if (rel.get("tag_name") != TAG or rel.get("name") != TITLE or rel.get("body") != BODY
                or rel.get("draft") is not False or rel.get("prerelease") is not True
                or rel.get("immutable") is True or type(rel.get("id")) is not int or rel["id"] <= 0):
            raise Halt("not the dedicated mutable gallery release")
        return rel["id"]

    def assets(self, release_id):
        rows = self.call("GET", f"/releases/{release_id}/assets?per_page=100")
        if type(rows) is not list or len(rows) >= 100:
            raise Halt("asset list was not complete")
        result = {}
        for row in rows:
            name, number = row.get("name"), row.get("id")
            if (not isinstance(name, str) or not (ASSET.fullmatch(name) or name in FEATURED_BLOBS)
                    or row.get("browser_download_url") != ASSETS + name
                    or type(number) is not int or number <= 0 or name in result):
                raise Halt("unexpected asset in the dedicated gallery release")
            result[name] = row
        return result

    def put_asset(self, release_id, name, payload):
        return self.call("POST", f"/releases/{release_id}/assets?" + urlencode({"name": name}),
                         upload=True, raw=True, data=payload, content_type=TYPES[name.rsplit(".", 1)[1]])

    def featured_downloads(self):
        result = {}
        for name, blob_sha in FEATURED_BLOBS.items():
            row = self.call("GET", f"/git/blobs/{blob_sha}")
            if row.get("sha") != blob_sha or row.get("encoding") != "base64":
                raise Halt("unexpected featured blob response")
            payload = b64decode("".join(row["content"].split()), validate=True)
            header = f"blob {len(payload)}\0".encode("ascii")
            if (not 0 < len(payload) <= MAX_ASSET_BYTES or row.get("size") != len(payload)
                    or sha1(header + payload).hexdigest() != blob_sha):
                raise Halt("featured source did not match the README artwork")
            result[name] = payload
        return result

    def readme(self):
        result = self.call("GET", "/contents/README.md?ref=main")
        if result.get("encoding") != "base64" or not re.fullmatch(r"[a-f0-9]{40}", result.get("sha", "")):
            raise Halt("unknown README representation")
        return b64decode(result["content"]).decode("utf-8"), result["sha"]

    def stage_candidate(self, block):
        path = f"/contents/{CANDIDATE_PATH}"
        current = self.call("GET", f"{path}?ref={CANDIDATE_BRANCH}")
        payload = json.dumps({"schema": 1, "block": block}, sort_keys=True) + "\n"
        body = {
            "branch": CANDIDATE_BRANCH, "message": "Stage the Pointify community gallery update",
            "content": b64encode(payload.encode()).decode("ascii"),
        }
        if current is not None:
            if current.get("encoding") != "base64" or not re.fullmatch(r"[a-f0-9]{40}", current.get("sha", "")):
                raise Halt("unknown gallery candidate representation")
            if b64decode(current["content"]) == payload.encode():
                return
            body["sha"] = current["sha"]
        self.call("PUT", path, data=body)

    def delete_asset(self, number):
        self.call("DELETE", f"/releases/assets/{number}")


def match(row, name, payload):
    return (row.get("name") == name and row.get("browser_download_url") == ASSETS + name
            and row.get("state") == "uploaded" and row.get("size") == len(payload)
            and row.get("digest") == "sha256:" + sha256(payload).hexdigest())


def with_preview_page_links(block):
    # Mirror the exact normal PR wrapper, not arbitrary HTML or destinations.
    image = re.compile(
        r'(<img src="' + re.escape(ASSETS) +
        r'(cursor-[a-f0-9]{64})\.png" alt="(?:Expert|Vector|Fire|Unicorn|Neon|Neon Alien) cursor" width="78">)'
    )
    return image.sub(
        lambda match: f'<a href="docs/community-gallery-previews/{match[2]}.md">{match[1]}</a>',
        block,
    )


def publish(client, block, desired, featured=None, *, existing_release_only=False):
    # Validate the current README before altering any GitHub assets.
    existing, readme_sha = client.readme()
    _, old_block, _ = split(existing)
    featured = featured or {}
    if not featured.keys() <= FEATURED_BLOBS.keys() or desired.keys() & featured.keys():
        raise Halt("unexpected featured assets")
    release_id = client.release(create=bool(desired or featured) and not existing_release_only)
    if release_id is None and existing_release_only:
        raise Halt("Dedicated gallery release is unavailable")
    old = client.assets(release_id) if release_id is not None else {}
    for name, payload in (desired | featured).items():
        row = old.get(name)
        if row is None:
            row = client.put_asset(release_id, name, payload)
        if not match(row, name, payload):
            raise Halt("asset integrity check failed; README not changed")
    # Refresh even an unchanged public snapshot so a consumer cannot apply a stale candidate.
    client.stage_candidate(block)
    if old_block not in (block, with_preview_page_links(block)):
        # Keep all linked assets until a normal PR has updated main.
        return len(desired) // 2, 0, True
    if existing_release_only:
        # The ordinary post-merge README run owns retirement of old assets.
        return len(desired) // 2, 0, False
    retired = {name for name in old.keys() - desired.keys() if ASSET.fullmatch(name)}
    if retired and client.readme()[1] != readme_sha:
        raise Halt("README changed before asset retirement")
    for name in sorted(retired):
        client.delete_asset(old[name]["id"])
    return len(desired) // 2, len(retired), False


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    args = parser.parse_args()
    if (os.environ.get("GITHUB_REPOSITORY") != REPO or os.environ.get("GITHUB_REF") != "refs/heads/main"
            or os.environ.get("GITHUB_EVENT_NAME") not in {"schedule", "workflow_dispatch", "push"}
            or os.environ.get("POINTIFY_GALLERY_GITHUB_PUBLISH_ENABLED") != "1"):
        raise SystemExit("Gallery publication not enabled in this context.")
    token = os.environ.get("GH_TOKEN", "")
    if not token:
        raise SystemExit("GitHub gallery credential unavailable.")
    try:
        block, assets = validate_bundle(args.bundle)
        client = GitHub(token, os.environ["GITHUB_SHA"])
        count, removed, pending = publish(client, block, assets, client.featured_downloads())
    except Halt as error:
        raise SystemExit(str(error)) from None
    except (KeyError, ValueError, OSError, TypeError):
        raise SystemExit("Gallery publication did not complete.") from None
    if pending:
        print(f"Staged a README candidate for {count} public community cursors. Main was not changed.")
    else:
        print(f"{count} community cursors in README; {removed} retired assets removed.")


if __name__ == "__main__":
    main()
