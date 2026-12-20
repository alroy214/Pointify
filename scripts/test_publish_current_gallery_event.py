import base64
import json
import unittest
from unittest.mock import patch

import publish_current_gallery_event as event
from publish_github_gallery import ASSETS, CANDIDATE_PATH, GitHub

STEM = "cursor-" + "a" * 64
NAME = STEM + ".png"
PROFILE = STEM + ".pointify"
BLOCK = "\n" + ASSETS + NAME + "\n" + ASSETS + PROFILE + "\n"
README = "before\n<!-- community-gallery:begin -->\nold\n<!-- community-gallery:end -->\nafter"


def snapshot(revision="same", image=b"exact"):
    return ({
        "README.md": README.replace("\nold\n", BLOCK).encode(),
        NAME: image, PROFILE: b"profile",
    }, revision)


class TransportTests(unittest.TestCase):
    def setUp(self):
        self.writes = []
        self.client = event.GuardedGitHub("synthetic", "f" * 40)

    def receive(self, _, method, path, **options):
        from hashlib import sha256
        if method == "GET":
            if path.startswith("/contents/README.md"):
                return {"encoding": "base64", "sha": "f" * 40,
                        "content": base64.b64encode(README.encode()).decode()}
            if path.startswith("/releases/tags/"):
                from publish_github_gallery import TAG, TITLE, BODY
                return {"tag_name": TAG, "name": TITLE, "body": BODY, "draft": False, "prerelease": True, "id": 4}
            if path.startswith("/releases/4/assets"):
                return []
            if path.startswith("/contents/" + CANDIDATE_PATH):
                return None
            raise AssertionError(path)
        self.writes.append((method, path))
        if method == "POST":
            name = path.split("=")[-1]
            payload = options["data"]
            return {"name": name, "browser_download_url": ASSETS + name, "state": "uploaded",
                    "size": len(payload), "digest": "sha256:" + sha256(payload).hexdigest()}
        if method == "PUT":
            public = json.loads(base64.b64decode(options["data"]["content"]))
            self.assertEqual({"schema": 1, "block": BLOCK}, public)
            return {}
        raise AssertionError(method)

    def run_snapshot(self, reader):
        with patch.object(GitHub, "call", autospec=True, side_effect=self.receive):
            return event.publish_ready(self.client, reader)

    def test_current_exact_snapshot_uses_only_existing_candidate_and_release(self):
        self.assertEqual((1, 0, True), self.run_snapshot(lambda _: snapshot()))
        self.assertEqual(["POST", "POST", "PUT"], [method for method, _ in self.writes])
        self.assertIsNone(self.client.recheck)

    def test_same_output_but_changed_receipt_blocks_first_upload(self):
        states = iter([snapshot(), snapshot(revision="superseded")])
        with self.assertRaises(event.Unavailable):
            self.run_snapshot(lambda _: next(states))
        self.assertEqual([], self.writes)

    def test_changed_bytes_block_candidate_even_after_first_exact_upload(self):
        states = iter([snapshot(), snapshot(), snapshot(image=b"changed")])
        with self.assertRaises(event.Unavailable):
            self.run_snapshot(lambda _: next(states))
        self.assertEqual(["POST"], [method for method, _ in self.writes])

    def test_exact_preview_never_scales_or_fabricates(self):
        profile = json.dumps({"image": base64.b64encode(b"stored-in-firebase").decode()})
        self.assertEqual(b"stored-in-firebase", event.exact_preview("expert", profile))
        with self.assertRaises(event.Unavailable):
            event.exact_preview("vector", profile)


if __name__ == "__main__":
    unittest.main()
