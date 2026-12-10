#!/usr/bin/env python3
"""Stage the Android client-only Firebase configuration, never an admin credential."""
import json
import os
from pathlib import Path
import re
import sys

ASSET = "pointify-community-preview.json"
FIXED = {
    "projectId": "pointify-community-preview",
    "appId": "1:124314541334:android:84676963672f6145518437",
    "senderId": "124314541334",
}


def make_client_config(value):
    if not value or len(value) > 4096:
        raise ValueError("Missing or oversized Preview Android client configuration")
    candidate = json.loads(value)
    allowed = set(FIXED) | {"apiKey", "webClientId"}
    if type(candidate) is not dict or any(k not in allowed for k in candidate):
        raise ValueError("Unexpected Preview client configuration fields")
    if any(candidate.get(k) != v for k, v in FIXED.items()):
        raise ValueError("Expected the registered Pointify Android Preview")
    key, web_id = candidate.get("apiKey"), candidate.get("webClientId")
    if not isinstance(key, str) or not re.fullmatch(r"AIza[A-Za-z0-9_-]{35}", key):
        raise ValueError("Expected a Firebase client API key")
    if web_id is not None and (
        not isinstance(web_id, str)
        or not re.fullmatch(r"124314541334-[A-Za-z0-9_-]+\.apps\.googleusercontent\.com", web_id)
    ):
        raise ValueError("Expected a Google sign-in client from the Preview project")
    return {**candidate, "enableAccountBackup": True, "enableExpertMedia": False}


def main():
    try:
        staged = make_client_config(os.environ.get("POINTIFY_PREVIEW_FIREBASE_CLIENT_CONFIG"))
    except (ValueError, TypeError):
        raise SystemExit("Invalid Preview Firebase client configuration; nothing staged") from None
    target = Path(sys.argv[1])
    target.mkdir(mode=0o700, parents=True, exist_ok=False)
    (target / ASSET).write_text(json.dumps(staged, sort_keys=True) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
