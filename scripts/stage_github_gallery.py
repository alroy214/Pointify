"""Read-only Firebase Preview to GitHub gallery files. Never publishes files."""
from base64 import b64decode
from datetime import datetime, timezone
from hashlib import sha256
import argparse
import json
import os
import re
from pathlib import Path

from firebase_gallery_catalog import Unavailable
from firebase_gallery_projection import plan
from firebase_gallery_sources import PREFIX, package_selected_profile, read_verified_sources
from firebase_gallery_vector import vector_svg
from firestore_server import FirestoreError
from stage_firebase_gallery import BEGIN, END, FEATURED, stage

PROJECT = "pointify-community-preview"
ASSETS = "https://github.com/alroy214/Pointify/releases/download/community-gallery/"


def build(db, readme, *, cutoff):
    """Package only the newest eligible three, in one read-only snapshot."""
    if db.prefix != PREFIX:
        raise Unavailable()
    stage(readme, [])  # Validate one managed block and the fixed featured inventory.

    def read(tx):
        community, gallery = db.read(tx, ("config", "community"), ("config", "communityGallery"),
                                     mask=["enabled", "publicReadEnabled"])
        if (community is None or gallery is None
                or community.fields.get("enabled") is not True
                or community.fields.get("publicReadEnabled") is not True
                or gallery.fields.get("enabled") is not True):
            raise Unavailable()
        vectors, experts, complete_vector, complete_expert = read_verified_sources(db, tx)
        index, meta, bindings = plan(vectors, experts, cutoff=cutoff,
                                     vector_complete=complete_vector, expert_complete=complete_expert)
        files, lines = {}, ["", "### Latest from the Community", ""]
        selected = index["ids"][:3]
        for pos, identifier in enumerate(selected, 1):
            kind = meta[identifier]["kind"]
            profile = package_selected_profile(db, tx, bindings[identifier])
            if kind == "vector":
                extension = ".svg"
                preview = vector_svg(profile)
            else:
                extension = ".png"
                preview = b64decode(json.loads(profile)["image"], validate=True)
            stem = "cursor-" + sha256(identifier.encode("ascii") + sha256(profile).digest() + sha256(preview).digest()).hexdigest()
            file_name, preview_name = stem + ".pointify", stem + extension
            files[file_name], files[preview_name] = profile, preview
            label = "Expert" if kind == "expert" else "Vector"
            lines.append(f'{pos}. **{label}** '
                         f'<img src="{ASSETS}{preview_name}" alt="{label} cursor" width="78"> '
                         f'[Download]({ASSETS}{file_name})')
        if not selected:
            lines.append("No public Community cursors are available right now.")
        prefix, remainder = readme.split(BEGIN, 1)
        _, suffix = remainder.split(END, 1)
        files["README.md"] = (prefix + BEGIN + "\n".join(lines) + "\n" + END + suffix).encode("utf-8")
        return files, []

    return db.transact(read, read_only=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    if (os.environ.get("GOOGLE_CLOUD_PROJECT") != PROJECT
            or os.environ.get("FIRESTORE_EMULATOR_HOST")
            or os.environ.get("FIREBASE_AUTH_EMULATOR_HOST")):
        raise SystemExit("Exact Firebase Preview context required.")
    try:
        token = os.environ.get("FIREBASE_PREVIEW_READ_ACCESS_TOKEN", "")
        if not re.fullmatch(r"[A-Za-z0-9._~-]{20,4096}", token):
            raise Unavailable()
        from firestore_server import Firestore
        db = Firestore(PROJECT, oauth_token=lambda: token)
        cutoff = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
        files = build(db, Path("README.md").read_text(encoding="utf-8"), cutoff=cutoff)
        # Runner-local directory is exclusively created; no artifacts are uploaded by this job.
        args.output.mkdir(mode=0o700)
        for name, payload in files.items():
            with (args.output / name).open("xb") as stream:
                stream.write(payload)
    except FirestoreError as error:
        codes = {"PERMISSION_DENIED", "UNAUTHENTICATED", "FAILED_PRECONDITION", "RESOURCE_EXHAUSTED", "UNAVAILABLE", "DEADLINE_EXCEEDED"}
        code = error.code if error.code in codes else "OTHER"
        raise SystemExit(f"Firestore read failed ({code}); no publish attempted.") from None
    except Exception:
        raise SystemExit("GitHub gallery staging failed; no Firebase or GitHub write attempted.") from None
    print(f"Prepared {(len(files) - 1) // 2} cursors in the runner's temporary directory.")


if __name__ == "__main__":
    main()
