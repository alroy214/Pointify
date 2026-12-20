"""Focused composition tests with only fake bounded reader and release transports."""
from hashlib import sha256
import unittest
from unittest.mock import Mock, patch

import stage_moderated_cursor_library as publisher
from library_release_assets import LIBRARY_RELEASE, Unavailable
from test_read_public_cursor_library import Fixture


class FakeRelease:
    def __init__(self, assets):
        self.assets = dict(assets)
        self.uploads = []

    def release_id(self):
        return 84

    def list_assets(self, release_id):
        if release_id != 84:
            raise AssertionError()
        return {name: self.row(name, n, blob)
                for n, (name, blob) in enumerate(sorted(self.assets.items()), 1)}

    def upload_asset(self, release_id, name, data):
        if release_id != 84:
            raise AssertionError()
        self.uploads.append(name)
        self.assets[name] = data
        return self.row(name, 99, data)

    @staticmethod
    def row(name, number, blob):
        return {"name": name, "id": number, "size": len(blob), "state": "uploaded",
                "browser_download_url": LIBRARY_RELEASE + name,
                "digest": "sha256:" + sha256(blob).hexdigest()}


class ModeratedLibraryTest(unittest.TestCase):
    def setUp(self):
        self.fixture = Fixture()
        self.release = FakeRelease(self.fixture.assets)
        self.stale = "cursor-" + "f" * 64
        self.previous = Mock(return_value=frozenset({self.stale}))
        self.sink = Mock(return_value="review candidate only")

    def stage(self, **overrides):
        options = dict(read_manifest=self.fixture.manifest, read_catalog=self.fixture.catalog,
                       read_file=self.fixture.file, release=self.release,
                       read_moderated_stems=self.previous, stage_candidate=self.sink)
        return publisher.stage_moderated_library(**(options | overrides))

    def test_existing_exact_assets_stage_only_normal_review_files_and_retirement(self):
        self.assertEqual("review candidate only", self.stage())
        (files, stale, retired), _ = self.sink.call_args
        self.assertIn("docs/community-cursor-library/README.md", files)
        self.assertNotIn("README.md", files)
        self.assertEqual((self.stale,), retired)
        self.assertEqual(("docs/community-cursor-library/cursors/" + self.stale + ".md",), stale)
        self.assertEqual([], self.release.uploads)

    def test_optional_asset_upload_is_accepted_only_after_independent_confirmation(self):
        missing = next(iter(self.release.assets))
        del self.release.assets[missing]
        with self.assertRaises(Unavailable):
            self.stage()
        self.sink.assert_not_called()
        self.assertEqual("review candidate only", self.stage(upload=True))
        self.assertEqual([missing], self.release.uploads)

    def test_stale_previous_inventory_or_changed_final_snapshot_never_stages(self):
        self.previous.side_effect = (frozenset({self.stale}), frozenset())
        with self.assertRaises(Unavailable):
            self.stage()
        self.sink.assert_not_called()
        self.previous.side_effect = None
        actual = publisher.confirm_library_assets

        def confirm_then_change(*args, **kwargs):
            result = actual(*args, **kwargs)
            self.fixture.data["revision"] = "0" * 64
            return result

        with patch.object(publisher, "confirm_library_assets", side_effect=confirm_then_change):
            with self.assertRaises(Unavailable):
                self.stage()
        self.sink.assert_not_called()
