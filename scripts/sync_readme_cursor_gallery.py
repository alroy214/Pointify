#!/usr/bin/env python3
"""Refresh only the README gallery from the existing public mixed catalog."""
import json
import os
from pathlib import Path
import re
from urllib.request import HTTPRedirectHandler, Request, build_opener

from community_gallery_render import BEGIN, END

# This route is distinct from the older Expert-only gallery-catalog.
BASE = "https://pointify-expert-preview-backup.onrender.com/api/expert/v2/"
FEED = BASE + "community-gallery/v1"
ENTRY_ID = re.compile(r"[0-9a-f]{64}")
MAX_BYTES = 8192

class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

def fetch():
    request = Request(FEED, headers={"Accept": "application/json", "Cache-Control": "no-cache"})
    with build_opener(NoRedirect()).open(request, timeout=15) as response:
        if response.status != 200 or response.headers.get_content_type() != "application/json":
            raise ValueError("Invalid catalog response")
        if "no-store" not in response.headers.get("Cache-Control", "").lower().split(", "):
            raise ValueError("Cacheable catalog")
        payload = response.read(MAX_BYTES + 1)
    if len(payload) > MAX_BYTES:
        raise ValueError("Catalog too large")
    return json.loads(payload)

def section(payload):
    if (type(payload) is not dict or set(payload) != {"schema", "complete", "entries"}
            or type(payload["schema"]) is not int or payload["schema"] != 1 or payload["complete"] is not True
            or type(payload["entries"]) is not list or len(payload["entries"]) > 3):
        raise ValueError("Incomplete mixed gallery")
    rows, seen = [], set()
    for index, entry in enumerate(payload["entries"], 1):
        if type(entry) is not dict or set(entry) != {"kind", "id"}:
            raise ValueError("Invalid entry")
        kind, key = entry["kind"], entry["id"]
        if kind not in ("vector", "expert") or type(key) is not str or not ENTRY_ID.fullmatch(key):
            raise ValueError("Invalid public identifier")
        if (kind, key) in seen:
            raise ValueError("Duplicate entry")
        seen.add((kind, key))
        route = BASE + "community-gallery/v1/" + kind + "/" + key
        # No inline user media: otherwise GitHub Camo can keep an old image.
        rows.append(f"| [View cursor {index}]({route}/preview) | [Download {index}]({route}/download) |")
    if not rows:
        return "No public community cursors are available."
    return "\n".join(["| Preview | Pointify file |", "| --- | --- |", *rows])

def replace(readme, value):
    pattern = re.compile(rf"(?m)^{re.escape(BEGIN)}\n.*?^{re.escape(END)}$", re.S)
    matches = list(pattern.finditer(readme))
    if len(matches) != 1 or readme.splitlines().count(BEGIN) != 1 or readme.splitlines().count(END) != 1:
        raise ValueError("Missing or ambiguous README gallery markers")
    return pattern.sub(lambda _: BEGIN + "\n" + value + "\n" + END, readme)

def main():
    readme = Path("README.md")
    before = readme.read_text(encoding="utf-8")
    value = "Community downloads are currently unavailable."
    failed = False
    if os.environ.get("COMMUNITY_GALLERY_ENABLED") == "true":
        try:
            value = section(fetch())
        except (OSError, ValueError):
            failed = True
    after = replace(before, value)
    if before != after:
        readme.write_text(after, encoding="utf-8")
    # The workflow commits removal of stale links even on an upstream failure.
    if failed and os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
            output.write("upstream_unavailable=true\n")

if __name__ == "__main__":
    main()
