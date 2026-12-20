import unittest
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory

from publish_github_gallery import ASSETS, FEATURED_BLOBS, Halt, publish, validate_bundle

STEM = "cursor-" + "a" * 64
OLD = "cursor-" + "b" * 64
FILES = {STEM + ".pointify": b"pointify fixture", STEM + ".svg": b"svg fixture"}
FRESH = "\n" + "\n".join(ASSETS + name for name in FILES) + "\n"
SOURCE = "before\n<!-- community-gallery:begin -->\nold\n<!-- community-gallery:end -->\nafter"


def asset(name, payload, number):
    return {"name": name, "id": number, "browser_download_url": ASSETS + name,
            "state": "uploaded", "size": len(payload), "digest": "sha256:" + sha256(payload).hexdigest()}


class GitHub:
    def __init__(self, fail_update=False):
        self.fail_update = fail_update
        self.calls = []
        self.candidate = None
        self.readme_content = SOURCE
        self.current = {OLD + ".svg": asset(OLD + ".svg", b"fixture", 23)}

    def readme(self):
        return self.readme_content, "blob"

    def release(self, *, create):
        return 4

    def assets(self, release_id):
        return dict(self.current)

    def put_asset(self, release_id, name, payload):
        self.calls.append(("upload", name))
        self.current[name] = asset(name, payload, len(self.current) + 25)
        return self.current[name]

    def stage_candidate(self, block):
        if block == self.candidate:
            return
        self.calls.append(("stage", block))
        if self.fail_update:
            raise Halt("rejected branch update")
        self.candidate = block

    def delete_asset(self, number):
        self.calls.append(("delete", number))
        self.current = {name: row for name, row in self.current.items() if row["id"] != number}


class GitHubPublish(unittest.TestCase):
    def test_creator_credit_is_exact_asset_only_and_keeps_column_position(self):
        from stage_firebase_gallery import MINI_CREATOR, MINI_CREATOR_STEMS, mini_creator_cells
        known = sorted(MINI_CREATOR_STEMS)
        self.assertEqual(3, len(known))
        self.assertEqual([MINI_CREATOR, "", MINI_CREATOR], mini_creator_cells([known[1], STEM, known[0]]))
        self.assertEqual([""], mini_creator_cells(["cursor-" + "d" * 64]))
        self.assertTrue(MINI_CREATOR.endswith("creators/pixel_mouse_6253/)"))

    def test_upload_then_wait_for_normal_pr_then_delete_idempotently(self):
        gh = GitHub()
        self.assertEqual((1, 0, True), publish(gh, FRESH, FILES))
        self.assertEqual(gh.calls, [("upload", STEM + ".pointify"), ("upload", STEM + ".svg"),
                                    ("stage", FRESH)])
        self.assertIn(OLD + ".svg", gh.current)
        self.assertEqual(SOURCE, gh.readme_content)
        gh.readme_content = SOURCE.replace("\nold\n", gh.candidate)
        gh.calls.clear()
        self.assertEqual((1, 1, False), publish(gh, FRESH, FILES))
        self.assertEqual(gh.calls, [("delete", 23)])
        self.assertTrue(gh.readme_content.startswith("before\n"))
        self.assertTrue(gh.readme_content.endswith("\nafter"))
        gh.calls.clear()
        self.assertEqual((1, 0, False), publish(gh, FRESH, FILES))
        self.assertEqual(gh.calls, [])

    def test_retirement_waits_for_exact_live_preview_links_and_preserves_unmanaged_assets(self):
        gh = GitHub()
        png = STEM + ".png"
        image = f'<img src="{ASSETS}{png}" alt="Fire cursor" width="78">'
        wrapped = f'<a href="docs/community-gallery-previews/{STEM}.md">{image}</a>'
        block = (
            "\n### Latest from the Community\n\n| **Fire** |\n| :---: |\n"
            f"| {image} |\n| [Download]({ASSETS}{STEM}.pointify) |\n"
        )
        desired = {STEM + ".pointify": FILES[STEM + ".pointify"], png: b"png fixture"}
        gh.current["other.zip"] = asset("other.zip", b"untouched", 24)
        gh.readme_content = SOURCE.replace("\nold\n", block.replace(image, wrapped.replace(STEM, OLD, 1)))
        self.assertEqual((1, 0, True), publish(gh, block, desired))
        self.assertIn(OLD + ".svg", gh.current)
        gh.readme_content = SOURCE.replace("\nold\n", block.replace(image, wrapped))
        self.assertEqual((1, 1, False), publish(gh, block, desired))
        self.assertNotIn(OLD + ".svg", gh.current)
        self.assertIn("other.zip", gh.current)

    def test_retirement_aborts_if_the_live_readme_moves(self):
        class MovingReadme(GitHub):
            def readme(self):
                return self.readme_content, "before" if self.candidate is None else "after"

        gh = MovingReadme()
        gh.readme_content = SOURCE.replace("\nold\n", FRESH)
        with self.assertRaisesRegex(Halt, "README changed before asset retirement"):
            publish(gh, FRESH, FILES)
        self.assertIn(OLD + ".svg", gh.current)

    def test_same_live_block_replaces_stale_candidate(self):
        gh = GitHub()
        empty = "\n### Latest from the Community\n\nNo public Community cursors are available right now.\n"
        gh.readme_content = SOURCE.replace("\nold\n", empty)
        gh.candidate = "stale"
        self.assertEqual((0, 1, False), publish(gh, empty, {}))
        self.assertEqual(gh.candidate, empty)
        self.assertEqual(gh.calls[0], ("stage", empty))

    def test_denied_readme_update_never_deletes_existing_release_assets(self):
        gh = GitHub(fail_update=True)
        with self.assertRaises(Halt):
            publish(gh, FRESH, FILES)
        self.assertIn(OLD + ".svg", gh.current)
        self.assertFalse(any(action == "delete" for action, _ in gh.calls))

    def test_only_community_assets_retire_and_featured_are_idempotent(self):
        gh = GitHub()
        gh.readme_content = SOURCE.replace("\nold\n", FRESH)
        name = "featured-neon-edge.svg"
        self.assertIn(name, FEATURED_BLOBS)
        self.assertEqual((1, 1, False), publish(gh, FRESH, FILES, {name: b"featured"}))
        self.assertIn(name, gh.current)
        gh.calls.clear()
        self.assertEqual((1, 0, False), publish(gh, FRESH, FILES))
        self.assertEqual([], gh.calls)
        self.assertIn(name, gh.current)

    def test_refuse_the_wrong_filenames_or_orphan_assets(self):
        with TemporaryDirectory() as path:
            folder = Path(path)
            folder.joinpath("README.md").write_text(SOURCE.replace("\nold\n", FRESH), encoding="utf-8")
            for name, payload in FILES.items():
                folder.joinpath(name).write_bytes(payload)
            self.assertEqual(validate_bundle(folder), (FRESH, FILES))
            folder.joinpath("Pointify.apk").write_bytes(b"unrelated fixture")
            with self.assertRaises(Halt):
                validate_bundle(folder)
