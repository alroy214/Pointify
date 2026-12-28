"""Focused offline publication guard tests."""
import json
import unittest
from unittest.mock import Mock, patch

import managed_cursor_library_draft as draft
from hashlib import sha256
from library_release_assets import LIBRARY_RELEASE, Unavailable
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

    def test_modern_job_token_reaches_oidc_and_scoped_release_without_exposure(self):
        modern = "ghs_12345_fixtureHeader.fixtureClaims.fixtureSignature"
        env = writer.WRITER_ID | {"GITHUB_SHA": COMMIT, "GH_TOKEN": modern}
        with patch.object(writer, "_open_verified_session", side_effect=Unavailable(modern)) as open_session:
            with self.assertRaises(SystemExit) as logged:
                writer.main(env)
        open_session.assert_called_once()
        self.assertIn("(oidc-request)", str(logged.exception))
        self.assertNotIn(modern, str(logged.exception))
        self.assertIsInstance(draft.DraftLibraryRelease(modern, COMMIT), draft.DraftLibraryRelease)
        self.assertIsInstance(draft.DraftLibraryRelease("ghs_legacyFixture", COMMIT), draft.DraftLibraryRelease)

    def test_malformed_job_bearer_is_rejected_before_oidc_and_cannot_inject_headers(self):
        for token in ("bad.space", "ghs_123_hdr.payload", "ghs_123_a.b.c\r\nOther: secret",
                      "ghs_123_" + "x" * 8193 + ".p.s"):
            env = writer.WRITER_ID | {"GITHUB_SHA": COMMIT, "GH_TOKEN": token}
            with patch.object(writer, "_open_verified_session") as open_session:
                with self.assertRaises(SystemExit) as raised:
                    writer.main(env)
            self.assertIn("(github-token-format)", str(raised.exception))
            open_session.assert_not_called()
            with self.assertRaises(Unavailable):
                draft.DraftLibraryRelease(token, COMMIT)

    def test_render_read_failure_has_fixed_stage_without_upstream_exception(self):
        env = writer.WRITER_ID | {"GITHUB_SHA": COMMIT, "GH_TOKEN": "ghs_legacyFixture"}

        def unavailable(*args, note, **kwargs):
            note("render-bundle-proof")
            raise Unavailable("sensitive upstream payload")

        with patch.object(writer, "_open_verified_session", side_effect=unavailable):
            with self.assertRaises(SystemExit) as raised:
                writer.main(env)
        self.assertIn("(render-bundle-proof)", str(raised.exception))
        self.assertNotIn("sensitive", str(raised.exception))

    def test_draft_only_does_not_stage_docs_but_public_mode_cannot_upload(self):
        env = writer.WRITER_ID | {"GITHUB_SHA": COMMIT, "GH_TOKEN": "fixture_token"}
        with patch.object(writer, "_open_verified_session", return_value=((), None)), \
                patch.object(writer, "_captured_snapshot"), patch.object(writer, "GitHub"), \
                patch.object(writer, "LibraryCandidate", autospec=True), patch.object(writer, "DraftLibraryRelease") as output, \
                patch.object(writer, "_manifest", return_value=("revision", {NAME: "digest"}, {NAME: b"fixture"})), \
                patch.object(writer, "confirm_private_draft_assets", return_value={NAME: "digest"}) as digest, \
                patch.object(writer, "stage_moderated_library", return_value=COMMIT) as stage:
            output.return_value.release_id.return_value = 53
            output.return_value.prepare.return_value = True
            self.assertEqual(("draft", 53, 1), writer.stage_from_workflow(env))
            digest.assert_called_once()
            stage.assert_not_called()
            digest.reset_mock()
            output.return_value.prepare.return_value = False
            self.assertEqual(("candidate", COMMIT, 1), writer.stage_from_workflow(env))
            self.assertIs(stage.call_args.kwargs["upload"], False)
            digest.assert_not_called()

class BatchDraft(draft.DraftLibraryRelease):
    """No network; records the exact independent release reads and writes."""
    def __init__(self, expected):
        super().__init__("fixture_token", COMMIT)
        self.record = (53, True, "untagged-012345678abcdef0")
        self.expected_names = frozenset(expected)
        self.assets = {}
        self.events = []

    def release_id(self):
        if self.record[1] is not True:
            raise Unavailable()
        return 53

    def row(self, name):
        asset = self.assets[name]
        return {"name": name, "id": tuple(sorted(self.expected_names)).index(name) + 1,
                "state": "uploaded", "size": len(asset), "digest": "sha256:" + sha256(asset).hexdigest(),
                "browser_download_url": LIBRARY_RELEASE + name}

    def list_assets(self, number):
        assert number == 53
        self.events.append(("list", len(self.assets)))
        return {name: self.row(name) for name in self.assets}

    def upload_asset(self, number, name, payload):
        assert number == 53 and name not in self.assets
        self.events.append(("upload", name))
        self.assets[name] = payload
        return self.row(name)


def full_snapshot(total=9):
    rows = {"vector": [], "expert": []}
    payloads = {}
    for i in range(total):
        kind = "vector" if i < 3 else "expert"
        stem = f"cursor-{i:064x}"
        png, profile = b"saved png pair" + bytes([i]), b"saved profile pair" + bytes([i])
        payloads[stem + ".png"] = png
        payloads[stem + ".pointify"] = profile
        rows[kind].append({
            "row": {"stem": stem, "kind": kind, "caption": "Vector" if kind == "vector" else "Expert",
                    "publishedAt": None},
            "pngDigest": sha256(png).hexdigest(), "profileDigest": sha256(profile).hexdigest(),
        })
    return ({"revision": "verified", "complete": True, "rows": rows["vector"]},
            {"revision": "verified", "complete": True, "rows": rows["expert"]}, payloads)


class CompletePrivateBatchTest(unittest.TestCase):
    def test_initial_eighteen_files_require_three_fresh_batches_then_independent_confirmation(self):
        approved = full_snapshot()
        release = BatchDraft(approved[2])

        def trusted():
            release.events.append(("fresh", len(release.assets)))
            return approved

        verified = draft.confirm_private_draft_assets(release, trusted)
        self.assertEqual(18, len(verified))
        self.assertEqual({name: sha256(blob).hexdigest() for name, blob in approved[2].items()}, verified)
        self.assertEqual([0, 0, 6, 12, 18], [n for event, n in release.events if event == "fresh"])
        self.assertEqual([0, 18], [n for event, n in release.events if event == "list"])

    def test_manual_private_stage_refreshes_once_after_all_uploads_and_verifies_exact_bytes(self):
        approved = full_snapshot()
        release = BatchDraft(approved[2])
        checks = []

        def trusted():
            checks.append(len(release.assets))
            return approved

        verified = draft.confirm_private_draft_assets(release, trusted, captured_snapshot=lambda: approved)
        self.assertEqual([18], checks)
        self.assertEqual(18, len(verified))
        self.assertIs(release.record[1], True)

    def test_manual_private_stage_never_reports_success_for_a_revised_snapshot(self):
        approved = full_snapshot()
        release = BatchDraft(approved[2])
        changed = (approved[0] | {"revision": "changed"}, approved[1] | {"revision": "changed"}, approved[2])
        with self.assertRaises(Unavailable):
            draft.confirm_private_draft_assets(release, lambda: changed, captured_snapshot=lambda: approved)
        self.assertEqual(18, len(release.assets))
        self.assertIs(release.record[1], True)

    def test_stale_after_first_batch_leaves_only_unpublished_partial_draft_and_no_success(self):
        approved = full_snapshot()
        release = BatchDraft(approved[2])
        superseded = (approved[0] | {"revision": "new"}, approved[1] | {"revision": "new"}, approved[2])
        with self.assertRaises(Unavailable):
            draft.confirm_private_draft_assets(release, lambda: approved if len(release.assets) < 6 else superseded)
        self.assertEqual(6, len(release.assets))
        self.assertIs(release.record[1], True)

    def test_conflicting_existing_assets_and_over_cap_fail_before_upload(self):
        for snapshot, corrupt in ((full_snapshot(13), False), (full_snapshot(), True)):
            release = BatchDraft(snapshot[2])
            if corrupt:
                release.assets[next(iter(snapshot[2]))] = b"wrong bytes"
            with self.assertRaises(Unavailable):
                draft.confirm_private_draft_assets(release, lambda: snapshot)
            self.assertFalse(any(event == "upload" for event, _ in release.events))


class OwnerAttributionOptInTest(unittest.TestCase):
    def setUp(self):
        self.env = writer.WRITER_ID | {
            "GH_TOKEN": "fixture_token", "GITHUB_SHA": COMMIT,
            "GITHUB_WORKFLOW_SHA": COMMIT, "GITHUB_ACTOR": "alroy214",
            "GITHUB_RUN_ID": "123456789", "GITHUB_RUN_ATTEMPT": "1",
            "POINTIFY_LIBRARY_OPERATION": "refresh-public", "POINTIFY_LIBRARY_WAKE": "",
            "POINTIFY_LIBRARY_EXPERT_ATTRIBUTION_V2": COMMIT,
            "POINTIFY_LIBRARY_EXPERT_ATTRIBUTION_RUN": "123456789",
        }

    def test_only_current_exact_run_selects_v2(self):
        select=lambda env: writer._expert_attribution_for_run(env,COMMIT,env["POINTIFY_LIBRARY_OPERATION"],env["POINTIFY_LIBRARY_WAKE"])
        self.assertIs(True,select(self.env))
        self.assertIs(False,select(self.env|{"POINTIFY_LIBRARY_EXPERT_ATTRIBUTION_V2":"","POINTIFY_LIBRARY_EXPERT_ATTRIBUTION_RUN":""}))
        self.assertIs(False,select(self.env|{"GITHUB_RUN_ID":"123456780"}))
        for change in ({"POINTIFY_LIBRARY_EXPERT_ATTRIBUTION_V2":""},{"POINTIFY_LIBRARY_EXPERT_ATTRIBUTION_RUN":""},
                       {"POINTIFY_LIBRARY_EXPERT_ATTRIBUTION_RUN":"0"},{"POINTIFY_LIBRARY_EXPERT_ATTRIBUTION_V2":"b"*40},
                       {"GITHUB_WORKFLOW_SHA":"b"*40},{"GITHUB_ACTOR":"wrong"},{"GITHUB_RUN_ATTEMPT":"2"},
                       {"POINTIFY_LIBRARY_OPERATION":"stage"},{"POINTIFY_LIBRARY_OPERATION":"recover-selected"},
                       {"POINTIFY_LIBRARY_OPERATION":"recover-legacy-reviewed-two"},{"POINTIFY_LIBRARY_WAKE":"a"*64}):
            with self.subTest(change=change),patch.object(writer,"_open_verified_session") as proof:
                with self.assertRaises(writer.WriterUnavailable):
                    writer.stage_from_workflow(self.env|change)
                proof.assert_not_called()

    def test_admitted_run_requests_v2_without_fallback_and_other_run_v1(self):
        for env,expected in ((self.env,True),(self.env|{"GITHUB_RUN_ID":"123456780"},False)):
            with self.subTest(expected=expected),patch.object(writer,"_open_verified_session",side_effect=Unavailable()) as proof,                    patch.object(writer,"ManagedPublicCandidate") as candidate,patch.object(writer,"ManagedPublicRelease") as release:
                with self.assertRaises(writer.WriterUnavailable):
                    writer.stage_from_workflow(env)
                proof.assert_called_once()
                self.assertEqual(expected,proof.call_args.kwargs.get("expert_attribution",False))
                candidate.assert_not_called()
                release.assert_not_called()
