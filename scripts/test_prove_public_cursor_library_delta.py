"""Offline delta proof fixtures; no Firebase or GitHub network calls."""
from hashlib import sha256
import unittest

from library_release_assets import LIBRARY_RELEASE, Unavailable
from prove_public_cursor_library_delta import (
    _LibraryGitHubRead, _LibraryReleaseRead, _ModeratedLibraryRead, prove_library_delta,
)
from test_read_public_cursor_library import Fixture


def asset(number, name, data):
    return {"id": number, "name": name, "size": len(data), "digest": "sha256:" + sha256(data).hexdigest(),
            "browser_download_url": LIBRARY_RELEASE + name, "state": "uploaded"}


class ReleaseReadFixture:
    def __init__(self, assets, *, change=False):
        self.assets, self.change, self.reads = assets, change, 0

    def list_assets(self, release):
        assert release == 17
        self.reads += 1
        return self.assets if self.reads == 1 or not self.change else {}

    def release_id(self):
        return 17


class DeltaTest(unittest.TestCase):
    def setUp(self):
        f = Fixture()
        self.bundle = (f.sources[0], f.sources[1], f.assets)
        self.public = {name: asset(i, name, value) for i, (name, value) in enumerate(f.assets.items(), 1)}
        self.old = "cursor-" + "a" * 64
        self.unknown = "cursor-" + "b" * 64
        self.first = next(iter(f.assets)).split(".")[0]
        self.trace = []

    def prove(self, release, *, fresh=None, main=None):
        return prove_library_delta(self.bundle, release=release,
            read_moderated_stems=lambda: frozenset((self.first, self.old)),
            assert_current_main=main or (lambda: self.trace.append("main")),
            assert_fresh=fresh or (lambda: self.trace.append("source")))

    def test_exact_added_retired_missing_and_direct_stale_counts(self):
        removed = next(iter(self.public))
        self.public.pop(removed)
        old_png = self.old + ".png"
        old_profile = self.old + ".pointify"
        unrelated = self.unknown + ".png"
        self.public[old_png] = asset(11, old_png, b"previous PNG")
        self.public[old_profile] = asset(12, old_profile, b"previous profile")
        self.public[unrelated] = asset(13, unrelated, b"unknown")
        release = ReleaseReadFixture(self.public)
        result = self.prove(release)
        self.assertEqual({"current_cursors": 2, "new_cursor_pages": 1, "stale_cursor_pages": 1,
                          "missing_current_assets": 1, "stale_direct_downloads": 2,
                          "unclassified_release_assets": 1}, result.__dict__)
        self.assertEqual(["main", "main", "source"], self.trace)
        self.assertEqual(2, release.reads)
        self.assertIn(old_png, self.public)

    def test_mutated_release_or_conflicting_bytes_fail_closed(self):
        with self.assertRaises(Unavailable):
            self.prove(ReleaseReadFixture(self.public, change=True))
        self.assertNotIn("source", self.trace)
        name = next(iter(self.public))
        self.public[name] = asset(16, name, b"changed exact bytes")
        with self.assertRaises(Unavailable):
            self.prove(ReleaseReadFixture(self.public))

    def test_partial_or_stale_authority_has_no_result(self):
        def stale():
            raise Unavailable()
        with self.assertRaises(Unavailable):
            self.prove(ReleaseReadFixture(self.public), fresh=stale)
        self.bundle = (self.bundle[0] | {"complete": False}, *self.bundle[1:])
        with self.assertRaises(Unavailable):
            self.prove(ReleaseReadFixture(self.public))
        self.assertNotIn("source", self.trace)

    def test_published_creators_tree_is_layout_not_moderated_cursor_inventory(self):
        reader = _ModeratedLibraryRead(object(), "a" * 40, open_review=False)
        reader.assert_current_main = lambda: None
        reader._tree_for = lambda _: "root"
        reader._subtree = lambda tree, name: name
        folder = lambda sha: {"sha": sha, "mode": "040000", "type": "tree"}
        blob = {"sha": "a" * 40, "type": "blob", "mode": "100644"}

        def entries(tree):
            if tree == "community-cursor-library":
                return {"README.md": blob, "cursors": folder("cursor-tree"), "creators": folder("do-not-read")}
            self.assertEqual("cursor-tree", tree)
            return {self.old + ".md": blob}

        reader._entries = entries
        self.assertEqual(frozenset((self.old,)), reader.read_moderated_stems())
        with self.assertRaises(Unavailable):
            reader.stage(None)

    def test_read_only_transports_refuse_network_write_verbs(self):
        with self.assertRaises(Unavailable):
            object.__new__(_LibraryGitHubRead).call("POST", "/git/commits", data={})
        with self.assertRaises(Unavailable):
            object.__new__(_LibraryReleaseRead)._call("DELETE", "https://example.invalid/")
