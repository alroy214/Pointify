"""Focused offline publication guard tests."""
import json
import unittest
from unittest.mock import Mock, patch

import managed_cursor_library_draft as draft
from library_release_assets import Unavailable
import stage_cursor_library_publication_workflow as writer

COMMIT = "a" * 40
NAME = "cursor-" + "b" * 64 + ".png"


def release_row(*, private=True):
    return {"id": 53, "tag_name": draft.TAG, "name": draft.TITLE, "body": draft._BODY,
            "draft": private, "prerelease": True, "url": draft.API + "/releases/53",
            "html_url": draft._LOCAL_REPO + "/releases/tag/" + ("untagged-012345678abcdef0" if private else draft.TAG)}


class DraftPolicyTest(unittest.TestCase):
    def setUp(self):
        self.release = draft.DraftLibraryRelease("fixture_token", COMMIT)

    def test_create_only_nonpublic_draft_after_terminal_release_inventory(self):
        self.release._call = Mock(side_effect=[([], None), (release_row(), None), ([release_row()], None)])
        self.assertIs(True, self.release.prepare(create=True, expected_names=frozenset({NAME})))
        call = self.release._call.call_args_list[1]
        self.assertEqual(("POST", draft.API + "/releases"), call.args)
        self.assertEqual({"tag_name": draft.TAG, "draft": True, "prerelease": True, "make_latest": "false",
                          "target_commitish": COMMIT, "name": draft.TITLE, "body": draft._BODY,
                          "generate_release_notes": False}, json.loads(call.kwargs["data"]))

    def test_published_state_cannot_upload_or_use_a_different_tag(self):
        self.release._call = Mock(return_value=([release_row(private=False)], None))
        self.assertIs(False, self.release.prepare(create=True, expected_names=frozenset({NAME})))
        with self.assertRaises(Unavailable):
            self.release.upload_asset(53, NAME, b"fixture")
        self.assertEqual(1, self.release._call.call_count)
        self.assertTrue(all(call.args[0] == "GET" for call in self.release._call.call_args_list))

    def test_draft_listing_cannot_contain_unverified_asset_or_new_release(self):
        asset = {"name": NAME, "id": 9, "url": draft.API + "/releases/assets/9",
                 "state": "uploaded", "size": 7, "digest": "sha256:" + "b" * 64,
                 "browser_download_url": draft._LOCAL_REPO + "/releases/download/untagged-012345678abcdef0/" + NAME}
        self.release._call = Mock(side_effect=[([release_row()], None), ([asset], None)])
        self.release.prepare(expected_names=frozenset({"other"}))
        with self.assertRaises(Unavailable):
            self.release.list_assets(53)
        self.release._call = Mock(return_value=(release_row(private=False), None))
        with self.assertRaises(Unavailable):
            self.release.upload_asset(53, NAME, b"fixture")
        self.assertTrue(all(call.args[0] == "GET" for call in self.release._call.call_args_list))

    def test_wrong_workflow_owner_or_branch_stops_before_network(self):
        env = writer.WRITER_ID | {"GITHUB_SHA": COMMIT, "GH_TOKEN": "fixture_token"}
        with patch.object(writer, "_open_verified_session") as proof, patch.object(writer, "DraftLibraryRelease") as output:
            for change in ({"GITHUB_ACTOR_ID": "1"}, {"GITHUB_REF": "refs/heads/a"},
                           {"GITHUB_WORKFLOW_REF": "alroy214/Pointify/.github/workflows/community-cursor-library.yml@refs/heads/main"}):
                with self.assertRaises(Unavailable):
                    writer.stage_from_workflow(env | change)
            proof.assert_not_called()
            output.assert_not_called()

    def test_draft_only_does_not_stage_docs_but_public_mode_cannot_upload(self):
        env = writer.WRITER_ID | {"GITHUB_SHA": COMMIT, "GH_TOKEN": "fixture_token"}
        with patch.object(writer, "_open_verified_session", return_value=((), None)), \
                patch.object(writer, "_captured_snapshot"), patch.object(writer, "GitHub"), \
                patch.object(writer, "LibraryCandidate"), patch.object(writer, "DraftLibraryRelease") as output, \
                patch.object(writer, "_manifest", return_value=("revision", {NAME: "digest"}, {NAME: b"fixture"})), \
                patch.object(writer, "confirm_library_assets", return_value={NAME: "digest"}) as digest, \
                patch.object(writer, "stage_moderated_library", return_value=COMMIT) as stage:
            output.return_value.release_id.return_value = 53
            output.return_value.prepare.return_value = True
            self.assertEqual(("draft", 53, 1), writer.stage_from_workflow(env))
            self.assertIs(digest.call_args.kwargs["upload"], True)
            stage.assert_not_called()
            digest.reset_mock()
            output.return_value.prepare.return_value = False
            self.assertEqual(("candidate", COMMIT, 1), writer.stage_from_workflow(env))
            self.assertIs(stage.call_args.kwargs["upload"], False)
            digest.assert_not_called()
