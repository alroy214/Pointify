"""Opt-in event receiver preserving the existing guarded gallery candidate path."""
from base64 import b64decode
from datetime import datetime, timezone
from hashlib import sha256
import json
import os

from firebase_gallery_catalog import Unavailable
from prepare_current_operation_gallery import prepare_current_operation_gallery
from publish_github_gallery import CANDIDATE_PATH, GitHub, Halt, REPO, publish, split
from wait_gallery_operation import OPAQUE, _read_only_firestore, read_operation, wait_for_ready


def exact_preview(kind, profile):
    # Expert profile packaging already validates the saved PNG against its
    # canonical Firebase SHA-256. Never re-render or resize event media.
    if kind != "expert":
        raise Unavailable()
    return b64decode(json.loads(profile)["image"], validate=True)


def candidate(files):
    content = files["README.md"].decode("utf-8")
    _, block, _ = split(content)
    assets = {name: payload for name, payload in files.items() if name != "README.md"}
    return block, assets


def fingerprint(block, assets):
    return block, {name: sha256(payload).digest() for name, payload in assets.items()}


class GuardedGitHub(GitHub):
    recheck = None

    def call(self, method, path, **options):
        if method != "GET":
            if self.recheck is None or method not in ("POST", "PUT"):
                raise Halt("No active event-gallery authorization")
            if (method == "POST" and (not options.get("upload") or not path.startswith("/releases/"))
                    or method == "PUT" and path != "/contents/" + CANDIDATE_PATH):
                raise Halt("Event receiver cannot write outside the existing gallery")
            self.recheck()
        return super().call(method, path, **options)


def publish_ready(client, read_current):
    initial, revision = read_current(client.readme()[0])
    block, assets = candidate(initial)
    frozen = fingerprint(block, assets)

    def recheck():
        files, fresh_revision = read_current(client.readme()[0])
        current = candidate(files)
        if fresh_revision != revision or fingerprint(*current) != frozen:
            raise Unavailable()

    client.recheck = recheck
    try:
        return publish(client, block, assets, existing_release_only=True)
    finally:
        client.recheck = None


def main(env):
    op, firebase, github = (
        env.get(key, "") for key in
        ("OPERATION_ID", "FIREBASE_PREVIEW_READ_ACCESS_TOKEN", "GH_TOKEN")
    )
    flags = ("POINTIFY_GALLERY_GITHUB_PUBLISH_ENABLED", "POINTIFY_GALLERY_OPERATION_WAIT_ENABLED",
             "POINTIFY_GALLERY_OPERATION_PREPARE_ENABLED", "POINTIFY_GALLERY_OPERATION_STAGE_ENABLED")
    if (env.get("GITHUB_REPOSITORY") != REPO or env.get("GITHUB_REF") != "refs/heads/main"
            or env.get("GITHUB_EVENT_NAME") != "workflow_dispatch"
            or env.get("GOOGLE_CLOUD_PROJECT") != "pointify-community-preview"
            or any(env.get(name) for name in ("FIRESTORE_EMULATOR_HOST", "FIREBASE_AUTH_EMULATOR_HOST"))
            or not OPAQUE.fullmatch(op) or not github or not all(env.get(flag) == "1" for flag in flags)):
        raise SystemExit("Event gallery publication is not enabled in this context.")
    try:
        if not wait_for_ready(op, lambda operation, timeout: read_operation(operation, firebase, timeout)):
            raise Unavailable()
        db = _read_only_firestore(firebase, prepare=True)
        cutoff = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
        client = GuardedGitHub(github, env["GITHUB_SHA"])

        def read_current(readme):
            revision = []
            files, _ = prepare_current_operation_gallery(
                db, readme, opaque_operation=op, cutoff=cutoff, review_enabled=True,
                preview_builder=exact_preview, observed_version=revision.append,
            )
            if len(revision) != 1:
                raise Unavailable()
            return files, revision[0]

        count, _, _ = publish_ready(client, read_current)
    except Unavailable:
        raise SystemExit("Event gallery deferred; no stale README candidate was staged.") from None
    except Exception:
        raise SystemExit("Event gallery could not complete.") from None
    print(f"Validated gallery candidate for {count} public cursors; main was not changed.")


if __name__ == "__main__":
    main(os.environ)
