"""Stage the Preview README gallery privately; no publication or Firebase writes."""
import json
import os
from datetime import datetime, timezone
from pathlib import Path
import re
import sys

from firebase_gallery_projection import project_current_preview_gallery

BEGIN = "<!-- community-gallery:begin -->"
END = "<!-- community-gallery:end -->"
FEATURED = ("Neon Edge", "Amethyst", "Phantom")
PROJECT = "pointify-community-preview"


def stage(readme, latest):
    if readme.count(BEGIN) != 1 or readme.count(END) != 1:
        raise ValueError("Invalid Community README markers")
    prefix, tail = readme.split(BEGIN)
    previous, suffix = tail.split(END) if END in tail else (None, None)
    if previous is None or "### Featured cursors" not in prefix:
        raise ValueError("Missing featured gallery context")
    header = "| " + " | ".join(f"**{name}**" for name in FEATURED) + " |"
    if header not in prefix.split("### Featured cursors", 1)[1]:
        raise ValueError("Unexpected featured gallery inventory")
    if len(latest) > 3:
        raise ValueError("Invalid Community selection")
    # Until a revocable guest origin is verified, preserve only the featured
    # assets in staged Markdown. IDs remain in the private structured plan.
    return {
        "featured": list(FEATURED),
        "community": latest,
        "packagedCount": sum(item.get("packaged") is True for item in latest),
        "guestLinksReady": False,
        "readme": prefix + BEGIN + "\n" + END + suffix,
    }


def main(output):
    token = os.environ.get("FIREBASE_PREVIEW_READ_ACCESS_TOKEN", "")
    if os.environ.get("FIREBASE_GALLERY_PROJECT") != PROJECT or not re.fullmatch(
        r"[A-Za-z0-9._~-]{20,4096}", token
    ):
        raise SystemExit("Preview gallery staging requires its approved short-lived read identity.")
    from firestore_server import Firestore
    try:
        db = Firestore(PROJECT, oauth_token=lambda: token)
        cutoff = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
        result = project_current_preview_gallery(db, cutoff=cutoff, apply=False, include_stage=True)
        candidate = stage(Path("README.md").read_text(encoding="utf-8"), result["latest"])
        fd = os.open(output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as stream:
            json.dump(candidate, stream, ensure_ascii=False)
    except Exception:
        raise SystemExit("Preview gallery staging failed; no README or Firebase publication was attempted.") from None
    print(f"Staged {len(FEATURED)} featured + {len(candidate['community'])} Community cursors privately.")


if __name__ == "__main__":
    main(sys.argv[1])
