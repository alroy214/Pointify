"""Offline exact-asset refresh with synthetic GitHub API/candidate fixtures."""
from hashlib import sha256
from unittest import TestCase
from unittest.mock import Mock, patch

from library_release_assets import LIBRARY_RELEASE, Unavailable
from refresh_managed_public_cursor_library import (
    LEDGER, ManagedPublicCandidate, ManagedPublicRelease, _creator_projection, _ledger_text, refresh_existing_public_library,
)
from render_creator_github_files import LIBRARY_DIR
from test_read_public_cursor_library import Fixture


def row(number, name, payload):
    return {"id": number, "name": name, "size": len(payload), "digest": "sha256:" + sha256(payload).hexdigest(),
            "browser_download_url": LIBRARY_RELEASE + name, "state": "uploaded"}


class Release:
    def __init__(self, initial, trace):
        self.assets = dict(initial)
        self.trace = trace

    def release_id(self):
        return 17

    def list_assets(self, release):
        assert release == 17
        return dict(self.assets)

    def upload_asset(self, release, name, payload):
        assert release == 17 and name not in self.assets
        self.trace.append(("upload", name))
        self.assets[name] = row(100 + len(self.assets), name, payload)
        return self.assets[name]

    def retire_asset(self, release, name, identity):
        assert release == 17
        current = self.assets[name]
        assert (current["id"], current["size"], current["digest"][7:]) == identity
        self.trace.append(("retire", name))
        del self.assets[name]


class Candidate:
    def __init__(self, context, trace):
        self.context, self.trace, self.staged = context, trace, None
        self.index = "# Community cursor library\n"

    def assert_current_main(self):
        pass

    def assert_no_typed_event_index(self):
        pass

    def read_context(self):
        return self.context

    def read_existing_index(self):
        return self.index

    def preflight(self, files, stale):
        pass

    def stage(self, files, stale, retired, *, before_update):
        before_update()
        self.trace.append(("stage", tuple(sorted(stale))))
        self.staged = files, stale, retired
        return "b" * 40


class FullPublicRefreshTest(TestCase):
    def setUp(self):
        fixture = Fixture()
        self.bundle = (*fixture.sources, fixture.assets)
        self.old = "cursor-" + "e" * 64
        self.live = next(iter(fixture.assets)).split(".")[0]
        self.old_files = {self.old + ".png": row(3, self.old + ".png", b"previous image"),
                          self.old + ".pointify": row(4, self.old + ".pointify", b"previous profile")}
        self.ledger = _ledger_text(17, {name: (r["id"], r["size"], r["digest"][7:])
                                       for name, r in self.old_files.items()})
        self.trace = []

    def fresh(self):
        self.trace.append(("fresh", None))

    def test_upload_current_retire_managed_then_stage_unrelated_assets_untouched(self):
        outsider = "cursor-" + "f" * 64 + ".png"
        release = Release(self.old_files | {outsider: row(8, outsider, b"unmanaged")}, self.trace)
        candidate = Candidate(({self.old: "# Old page\n"}, {}, self.ledger), self.trace)
        self.assertEqual(("b" * 40, 4), refresh_existing_public_library(
            self.bundle, assert_fresh=self.fresh, candidate=candidate, release=release,
        ))
        self.assertEqual(["fresh", "upload", "upload", "upload", "upload",
                          "fresh", "retire", "retire", "fresh", "stage"], [x[0] for x in self.trace])
        files, stale, retired = candidate.staged
        self.assertEqual((self.old,), retired)
        self.assertEqual((f"{LIBRARY_DIR}/cursors/{self.old}.md",), stale)
        self.assertIn(LEDGER, files)
        self.assertNotIn(outsider, files[LEDGER])
        self.assertEqual({outsider, *self.bundle[2]}, release.assets.keys())

    def test_old_without_exact_managed_receipt_or_replaced_asset_never_writes(self):
        for prior in (None, self.ledger.replace('"id":3', '"id":99')):
            with self.subTest(prior=prior is not None):
                release = Release(self.old_files, self.trace)
                candidate = Candidate(({self.old: "# Old page\n"}, {}, prior), self.trace)
                with self.assertRaises(Unavailable):
                    refresh_existing_public_library(self.bundle, assert_fresh=self.fresh,
                                                    candidate=candidate, release=release)
                self.assertFalse(self.trace)
                self.assertEqual(self.old_files, release.assets)

    def test_refresh_candidate_preflight_failure_is_before_asset_writes(self):
        release = Release({}, self.trace)
        candidate = Candidate(({}, {}, None), self.trace)
        candidate.preflight = Mock(side_effect=Unavailable())
        phases = []
        with self.assertRaises(Unavailable):
            refresh_existing_public_library(self.bundle, assert_fresh=self.fresh,
                                            candidate=candidate, release=release, note=phases.append)
        self.assertEqual("github-refresh-candidate-preflight", phases[-1])
        self.assertFalse(self.trace)

    def test_typed_event_index_blocks_refresh_before_any_write(self):
        release = Release(self.old_files, self.trace)
        candidate = Candidate(({self.old: "# Old page\n"}, {}, self.ledger), self.trace)
        candidate.assert_no_typed_event_index = Mock(side_effect=Unavailable())
        candidate.read_context = Mock(side_effect=AssertionError("must not read legacy context"))
        phases = []
        with self.assertRaises(Unavailable):
            refresh_existing_public_library(self.bundle, assert_fresh=self.fresh,
                                            candidate=candidate, release=release, note=phases.append)
        candidate.assert_no_typed_event_index.assert_called_once_with()
        candidate.read_context.assert_not_called()
        self.assertEqual("github-refresh-typed-event-index", phases[-1])
        self.assertEqual(self.old_files, release.assets)
        self.assertFalse(self.trace)
        self.assertIsNone(candidate.staged)

    def test_typed_event_index_presence_fails_closed_without_reading_payload(self):
        sink = ManagedPublicCandidate(Mock(), "a" * 40)
        sink.assert_current_main = Mock()
        sink._tree_for = Mock(return_value="b" * 40)
        sink._subtree = Mock(return_value="c" * 40)
        sink._entries = Mock(return_value={"unrelated": {}})
        sink._text = Mock(side_effect=AssertionError("no typed ledger read"))
        sink.assert_no_typed_event_index()
        sink._subtree.assert_called_with("b" * 40, "docs")
        sink._entries.assert_called_with("c" * 40)
        for unknown in ({"mode": "100644", "type": "blob"},
                        {"mode": "040000", "type": "tree"}, {}):
            sink._entries.return_value = {"community-cursor-event-index.json": unknown}
            with self.subTest(entry=unknown), self.assertRaises(Unavailable):
                sink.assert_no_typed_event_index()
        sink._subtree.return_value = None
        with self.assertRaises(Unavailable):
            sink.assert_no_typed_event_index()
        sink._text.assert_not_called()

    def test_refresh_targets_only_exact_main_scoped_ref(self):
        gh = Mock()
        main, commit = "a" * 40, "b" * 40
        target = "refs/heads/automation/community-cursor-library-refresh-" + main
        sink = ManagedPublicCandidate(gh, main)
        gh.call.side_effect = [[], {"ref": target}, {"ref": target, "object": {"type": "commit", "sha": commit}}]
        self.assertIsNone(sink._staging_tip())
        sink._publish_candidate(None, commit)
        self.assertEqual(("POST", "/git/refs"), gh.call.call_args_list[1].args)
        self.assertEqual({"ref": target, "sha": commit}, gh.call.call_args_list[1].kwargs["data"])

    def test_after_source_drift_no_docs_or_retirement(self):
        release = Release(self.old_files, self.trace)
        candidate = Candidate(({self.old: "# Old page\n"}, {}, self.ledger), self.trace)

        def before_phase():
            if self.trace:
                raise Unavailable()
            self.fresh()

        with self.assertRaises(Unavailable):
            refresh_existing_public_library(self.bundle, assert_fresh=before_phase, candidate=candidate, release=release)
        self.assertIsNone(candidate.staged)
        self.assertTrue(self.old_files.keys() <= release.assets.keys())
        self.assertFalse(any(action == "retire" for action, _ in self.trace))

    def test_current_only_bootstrap_confirms_pairs_preserves_curated_page(self):
        fixtures = self.bundle[2]
        initial = {name: row(i, name, body) for i, (name, body) in enumerate(fixtures.items(), 1)}
        release = Release(initial, self.trace)
        previous = "# Reviewed exact cursor page\n"
        candidate = Candidate(({self.live: previous}, {}, None), self.trace)
        refresh_existing_public_library(self.bundle, assert_fresh=self.fresh, candidate=candidate, release=release)
        self.assertEqual(["fresh", "stage"], [x[0] for x in self.trace])
        self.assertEqual(previous, candidate.staged[0][f"{LIBRARY_DIR}/cursors/{self.live}.md"])
        self.assertEqual(initial, release.assets)

    def test_only_exact_retired_columns_removed_from_generated_creator_page(self):
        host = "pixel_mouse_6253"
        path = f"{LIBRARY_DIR}/creators/{host}/README.md"
        old, keep = self.old, self.live
        cells = f"""# {host}

## Expert

| **[Example](../../cursors/{old}.md)** | **[Keep](../../cursors/{keep}.md)** |
| :---: | :---: |
| <img src="{LIBRARY_RELEASE}{old}.png"> | <img src="{LIBRARY_RELEASE}{keep}.png"> |
| `{host}` | `{host}` |
| [Download]({LIBRARY_RELEASE}{old}.pointify) | [Download]({LIBRARY_RELEASE}{keep}.pointify) |
"""
        updated, owners = _creator_projection({path: cells}, {old})
        self.assertNotIn(old, updated[path])
        self.assertIn(keep, updated[path])
        self.assertEqual({old: host, keep: host}, owners)
        with self.assertRaises(Unavailable):
            _creator_projection({path: cells + f"Other reference: {old}\n"}, {old})

    def test_exact_fixed_delete_api_never_uses_filename_or_generic_path(self):
        name, record = next(iter(self.old_files.items()))
        identity = (record["id"], record["size"], record["digest"][7:])
        release = object.__new__(ManagedPublicRelease)
        release._token = "fixture"
        release.release_id = Mock(return_value=17)
        release.list_assets = Mock(return_value=self.old_files)
        release._http = Mock()

        class Response:
            status = 204
            def __enter__(self):
                return self
            def __exit__(self, *_args):
                pass
            def geturl(self):
                return "https://api.github.com/repos/alroy214/Pointify/releases/assets/" + str(identity[0])
            def read(self, amount):
                assert amount == 1
                return b""

        release._http.open.return_value = Response()
        with self.assertRaises(Unavailable):
            release.retire_asset(17, name, (999, *identity[1:]))
        release._http.open.assert_not_called()
        release.retire_asset(17, name, identity)
        request = release._http.open.call_args.args[0]
        self.assertEqual(("DELETE", Response().geturl()), (request.get_method(), request.full_url))

    def test_protected_workflow_refresh_reuses_owner_boundary_and_same_oidc(self):
        import stage_cursor_library_publication_workflow as workflow
        token = "ghs_" + "x" * 32
        env = dict(workflow.WRITER_ID) | {"GH_TOKEN": token, "GITHUB_SHA": "a" * 40,
            "POINTIFY_LIBRARY_OPERATION": "refresh-public", "POINTIFY_LIBRARY_WAKE": "c" * 64}
        with patch.object(workflow, "_open_verified_session", return_value=(self.bundle, self.fresh)) as proof:
            with patch.object(workflow, "refresh_existing_public_library", return_value=("b" * 40, 4)) as refresh:
                self.assertEqual(("refresh", "b" * 40, 4), workflow.stage_from_workflow(env))
                self.assertEqual(workflow.AUDIENCE, proof.call_args.kwargs["audience"])
                self.assertEqual(workflow.WRITER_ID, proof.call_args.kwargs["job_identity"])
                self.assertEqual(self.bundle, refresh.call_args.args[0])
                for bad in ({"GITHUB_ACTOR_ID": "999"}, {"POINTIFY_LIBRARY_WAKE": "../readme"}):
                    with self.assertRaises(Unavailable):
                        workflow.stage_from_workflow(env | bad)
                self.assertEqual(1, proof.call_count)
