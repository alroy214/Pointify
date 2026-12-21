"""Focused composition tests with only fake bounded reader and release transports."""
from hashlib import sha256
import unittest
from unittest.mock import Mock, patch

import stage_moderated_cursor_library as publisher
import verify_public_cursor_library_workflow as proof
from library_release_assets import LIBRARY_RELEASE, Unavailable
from test_read_public_cursor_library import Fixture, canonical
from test_verify_public_cursor_library_workflow import Response, frame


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

    def test_stream_capture_runs_moderated_read_only_staging_without_per_file_transfers(self):
        wire, manifest = frame(self.fixture), canonical(self.fixture.data)
        calls = []

        def open_request(req, **_):
            calls.append(req.full_url)
            if req.full_url == proof._BUNDLE:
                return Response(proof._BUNDLE, wire, "application/octet-stream")
            return Response(proof._MANIFEST, manifest, "application/json")

        with patch.object(proof, "build_opener") as opener, patch.object(proof, "_mint_job_token") as mint:
            opener.return_value.open.side_effect = open_request
            mint.return_value = "fixture.signed.jwt"
            snapshot = proof.capture_library_snapshot_from_workflow(dict(proof._EXPECTED))
            result = self.stage(read_current_snapshot=snapshot, read_manifest=None, read_catalog=None, read_file=None)
            self.assertEqual("review candidate only", result)
            self.assertEqual([proof._BUNDLE] + [proof._MANIFEST] * 5, calls)
            self.assertEqual([], self.release.uploads)
            self.sink.assert_called_once()
            with self.assertRaises(Unavailable):
                self.stage(read_current_snapshot=snapshot)  # ambiguous second source is not allowed

    def test_manual_read_only_capture_needs_just_one_fresh_proof_before_branch_write(self):
        wire, manifest = frame(self.fixture), canonical(self.fixture.data)
        for revised in (False, True):
            calls = []
            self.sink.reset_mock()
            changed = canonical(self.fixture.data | {"revision": "0" * 64})

            def open_request(req, **_):
                calls.append(req.full_url)
                if req.full_url == proof._BUNDLE:
                    return Response(proof._BUNDLE, wire, "application/octet-stream")
                return Response(proof._MANIFEST, changed if revised else manifest, "application/json")

            with patch.object(proof, "build_opener") as opener, patch.object(proof, "_mint_job_token") as mint:
                opener.return_value.open.side_effect = open_request
                mint.return_value = "fixture.signed.jwt"
                captured, refresh = proof._open_verified_session(
                    dict(proof._EXPECTED), capture=True, defer_initial_refresh=True,
                )
                snapshot = proof._captured_snapshot(captured, refresh)
                args = dict(read_current_snapshot=snapshot, read_manifest=None, read_catalog=None,
                            read_file=None, captured_snapshot=lambda: captured)
                if revised:
                    with self.assertRaises(Unavailable):
                        self.stage(**args)
                    self.sink.assert_not_called()
                else:
                    self.assertEqual("review candidate only", self.stage(**args))
                    self.sink.assert_called_once()
                self.assertEqual([proof._BUNDLE, proof._MANIFEST], calls)
                self.assertEqual([], self.release.uploads)
                with self.assertRaises(Unavailable):
                    self.stage(upload=True, **args)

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
