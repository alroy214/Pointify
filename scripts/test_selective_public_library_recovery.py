"""Synthetic selective recovery, using only offline exact release fixtures."""
from base64 import b64encode
from copy import deepcopy
from hashlib import sha256
import json
from unittest import TestCase
from unittest.mock import patch

import stage_cursor_library_publication_workflow as writer

from library_release_assets import Unavailable, _manifest
from refresh_managed_public_cursor_library import LEDGER, _ledger_ids, _ledger_text
from render_creator_github_files import LIBRARY_DIR, render_public_cursor_library
from selective_public_library_recovery import INDEX, recover_selected_public_library, recover_exact_selected_public_library
from selected_regular_library_client import decode_selected, request_for, _canonical
from test_read_public_cursor_library import Fixture
from test_refresh_managed_public_cursor_library import Candidate, Release, row


class SelectiveRecoveryTest(TestCase):
    def setUp(self):
        f = Fixture()
        self.bundle = (*f.sources, f.assets)
        self.regular, self.expert, self.assets = self.bundle
        for number in range(3, 9):
            stem = "cursor-" + str(number) * 64
            item = deepcopy(self.regular["rows"][0])
            item["row"]["stem"] = stem
            for suffix, key in (("png", "pngDigest"), ("pointify", "profileDigest")):
                blob = (stem + suffix).encode("ascii")
                item[key] = sha256(blob).hexdigest()
                self.assets[stem + "." + suffix] = blob
            self.regular["rows"].append(item)
        self.selected = self.regular["rows"][0]["row"]["stem"]
        self.unlinked = self.regular["rows"][1]["row"]["stem"]
        self.old_expert = self.expert["rows"][0]["row"]["stem"]
        _, expected, _ = _manifest(lambda: self.bundle)
        rendered, _, _ = render_public_cursor_library(regular=self.regular, expert=self.expert,
                                                      public_assets=expected, previous_stems=frozenset())
        _, expert_block = rendered[INDEX].split("\n## Expert\n")
        self.index = "# Moderated library\n\n## Regular\n\nNo cursors listed in this category yet.\n\n## Expert\n" + expert_block
        self.pages = {self.old_expert: rendered[f"{LIBRARY_DIR}/cursors/{self.old_expert}.md"],
                      self.unlinked: "# Retained unlinked review\n"}
        self.initial = {name: row(i, name, payload) for i, (name, payload) in enumerate(self.assets.items(), 1)
                        if name.startswith((self.old_expert, self.unlinked))}
        self.trace = []
        self.ledger = None

    def approval(self, *stems):
        return {stem: tuple(sha256(self.assets[stem + "." + suffix]).hexdigest()
                            for suffix in ("png", "pointify")) for stem in stems}

    def run_recovery(self, selected=None, initial=None, fresh=None):
        release = Release(self.initial if initial is None else initial, self.trace)
        candidate = Candidate((self.pages, {}, self.ledger), self.trace)
        candidate.read_selective_context = lambda: (self.index, self.pages, self.ledger)
        self.candidate, self.release = candidate, release
        return recover_selected_public_library(
            self.bundle, selected=self.approval(self.selected) if selected is None else selected,
            read_current_bundle=fresh or (lambda: self.bundle), candidate=candidate, release=release,
        )

    def test_selected_only_and_exact_existing_state_preserved(self):
        self.assertEqual(("b" * 40, 2), self.run_recovery())
        files, stale, retired = self.candidate.staged
        self.assertEqual(((), ()), (stale, retired))
        self.assertEqual(set(self.initial) | {self.selected + ".png", self.selected + ".pointify"},
                         set(self.release.assets))
        for name in self.initial:
            self.assertEqual(self.initial[name], self.release.assets[name])
        for stem, text in self.pages.items():
            self.assertEqual(text, files[f"{LIBRARY_DIR}/cursors/{stem}.md"])
        self.assertEqual(self.index.split("\n## Expert\n")[1], files[INDEX].split("\n## Expert\n")[1])
        self.assertIn(self.selected, files[INDEX])
        self.assertNotIn(self.unlinked, files[INDEX])
        self.assertFalse(any("/creators/" in path for path in files))
        ledger = _ledger_ids(files[LEDGER], 17, frozenset(set(self.pages) | {self.selected}))
        self.assertEqual({s + "." + t for s in (self.old_expert, self.selected) for t in ("png", "pointify")},
                         set(ledger))
        self.assertFalse(any(action == "retire" for action, _ in self.trace))

    def test_wrong_digest_missing_evidence_unlinked_or_over_cap_fail_before_upload(self):
        invalid = [self.approval(self.selected) | {self.selected: ("0" * 64, "0" * 64)},
                   self.approval(self.unlinked),
                   self.approval(*(r["row"]["stem"] for r in self.regular["rows"][:5])),
                   {"cursor-" + "f" * 64: ("0" * 64, "0" * 64)}]
        for selected in invalid:
            with self.subTest(selected=len(selected)):
                with self.assertRaises(Unavailable):
                    self.run_recovery(selected)
                self.assertEqual([], self.trace)
        approval = self.approval(self.selected)
        del self.assets[self.selected + ".png"]
        with self.assertRaises(Unavailable):
            self.run_recovery(approval)
        self.assertEqual([], self.trace)

    def test_partial_and_complete_preexisting_selected_pairs_are_rejected_before_upload(self):
        name = self.selected + ".png"
        existing = row(89, name, self.assets[name])
        other = self.selected + ".pointify"
        for initial in (self.initial | {name: existing},
                        self.initial | {name: existing, other: row(90, other, self.assets[other])}):
            with self.subTest(assets=len(initial)):
                with self.assertRaises(Unavailable):
                    self.run_recovery(initial=initial)
                self.assertEqual(initial, self.release.assets)
                self.assertEqual([], self.trace)
                self.assertIsNone(self.candidate.staged)
        # A selected page, even one already linked to exact bytes, is not initial recovery.
        self.pages[self.selected] = "# Previous page\n"
        with self.assertRaises(Unavailable):
            self.run_recovery()
        self.assertEqual([], self.trace)

    def test_conflicting_existing_pair_or_source_drift_never_stages(self):
        name = self.selected + ".png"
        with self.assertRaises(Unavailable):
            self.run_recovery(initial=self.initial | {name: row(89, name, b"wrong")})
        self.assertEqual([], self.trace)
        def drift():
            fresh = deepcopy(self.bundle)
            fresh[0]["rows"][0]["row"]["publishedAt"] = "2026-01-02T00:00:00Z"
            return fresh
        with self.assertRaises(Unavailable):
            self.run_recovery(fresh=drift)
        self.assertEqual([], self.trace)
        self.assertIsNone(self.candidate.staged)

    def test_two_batches_each_bounded_without_retiring_or_adopting_other_rows(self):
        selected = [r["row"]["stem"] for r in self.regular["rows"] if r["row"]["stem"] != self.unlinked]
        self.assertEqual(("b" * 40, 6), self.run_recovery(self.approval(*selected[:3])))
        first = dict(self.release.assets)
        first_files, _, _ = self.candidate.staged
        self.index, self.ledger = first_files[INDEX], first_files[LEDGER]
        self.pages = {path.rsplit("/", 1)[1][:-3]: content for path, content in first_files.items()
                      if "/cursors/" in path}
        self.trace.clear()
        # A later disjoint reviewed mapping cannot overwrite earlier exact uploads.
        self.assertEqual(("b" * 40, 6), self.run_recovery(self.approval(*selected[3:]), initial=first))
        self.assertTrue(all(self.release.assets[name] == identity for name, identity in first.items()))
        second_files, _, _ = self.candidate.staged
        for stem, text in self.pages.items():
            self.assertEqual(text, second_files[f"{LIBRARY_DIR}/cursors/{stem}.md"])
        for stem in selected:
            self.assertIn(stem, second_files[INDEX])
        self.assertFalse(any(action == "retire" for action, _ in self.trace))

    def test_established_batch_and_stage_freshness_exact_baseline(self):
        calls = []
        def fresh():
            calls.append(len(self.release.assets))
            return self.bundle
        self.run_recovery(fresh=fresh)
        self.assertEqual([len(self.initial), len(self.initial) + 2], calls)
        self.trace.clear()
        calls.clear()
        def changed_baseline():
            calls.append(None)
            if len(calls) == 2:
                self.candidate.read_selective_context = lambda: (self.index + "\n", self.pages, None)
            return self.bundle
        with self.assertRaises(Unavailable):
            self.run_recovery(fresh=changed_baseline)
        self.assertIsNone(self.candidate.staged)
        self.assertTrue(all(self.release.assets[name] == original for name, original in self.initial.items()))

    def target(self):
        alias, ident = "a" * 32, "b" * 32
        pair = self.approval(self.selected)[self.selected]
        selected = {self.selected: (*pair, ident)}
        row_ = dict(self.regular["rows"][0]["row"])
        meta = {"id": ident, "row": row_, "pngSha256": pair[0], "profileSha256": pair[1]}
        revision = sha256(_canonical({"schema": 1, "kind": "selected-regular", "creatorAlias": alias,
                                      "rows": [meta]})).hexdigest()
        wire = {"schema": 1, "kind": "selected-regular", "creatorAlias": alias, "revision": revision,
                "rows": [meta | {"pngBase64": b64encode(self.assets[self.selected + ".png"]).decode("ascii"),
                                 "profileBase64": b64encode(self.assets[self.selected + ".pointify"]).decode("ascii")}]}
        proof = decode_selected(_canonical(wire), alias=alias, selected=selected)
        return alias, selected, wire, proof

    def test_selected_wire_exact_set_rejects_extra_wrong_alias_digest_or_revision(self):
        alias, selected, wire, proof = self.target()
        self.assertEqual(1, len(proof.rows))
        self.assertEqual({self.selected + ".png", self.selected + ".pointify"}, set(proof.assets))
        self.assertEqual("b" * 32, request_for(alias, selected)["targets"][0]["id"])
        changes = []
        for key, value in (("creatorAlias", "c" * 32), ("revision", "f" * 64), ("kind", "whole-library")):
            changes.append(wire | {key: value})
        for key, value in (("id", "c" * 32), ("pngBase64", "YQ=="), ("pngSha256", "0" * 64),
                           ("privateId", "synthetic-private-field")):
            changes.append(wire | {"rows": [wire["rows"][0] | {key: value}]})
        changes.extend([wire | {"rows": []}, wire | {"rows": wire["rows"] * 2}])
        for variant in changes:
            with self.assertRaises(Unavailable):
                decode_selected(_canonical(variant), alias=alias, selected=selected)

    def test_exact_selected_only_preserves_old_untracked_pages_assets_and_partial_ledger(self):
        alias, selected, wire, proof = self.target()
        for old_ledger in (None, _ledger_text(17, {name: (r["id"], r["size"], r["digest"][7:])
                                                   for name, r in self.initial.items() if name.startswith(self.old_expert)})):
            with self.subTest(prior=old_ledger is not None):
                release = Release(self.initial, self.trace)
                candidate = Candidate((self.pages, {}, old_ledger), self.trace)
                candidate.read_selective_context = lambda: (self.index, self.pages, old_ledger)
                self.assertEqual(("b" * 40, 2), recover_exact_selected_public_library(
                    proof, alias=alias, selected=selected, read_current_proof=lambda: proof,
                    candidate=candidate, release=release))
                files, stale, retired = candidate.staged
                self.assertEqual(((), ()), (stale, retired))
                for stem, text in self.pages.items():
                    self.assertEqual(text, files[f"{LIBRARY_DIR}/cursors/{stem}.md"])
                self.assertEqual(self.index.split("\n## Expert\n")[1], files[INDEX].split("\n## Expert\n")[1])
                self.assertFalse(any("/creators/" in name for name in files))
                self.assertTrue(all(release.assets[key] == identity for key, identity in self.initial.items()))
                tracked = _ledger_ids(files[LEDGER], 17, frozenset(self.pages) | set(selected))
                expected = set(proof.assets) | (set() if old_ledger is None else
                                                {name for name in self.initial if name.startswith(self.old_expert)})
                self.assertEqual(expected, set(tracked))
                self.assertFalse(any(name.startswith(self.unlinked) for name in tracked))
                self.assertFalse(any(action == "retire" for action, _ in self.trace))
                self.trace.clear()

    def test_exact_target_rejects_old_broken_browse_link_and_partial_asset_before_create(self):
        alias, selected, wire, proof = self.target()
        for initial, index in ((self.initial | {self.selected + ".png": row(99, self.selected + ".png", proof.assets[self.selected + ".png"])}, self.index),
                               ({k:v for k,v in self.initial.items() if k != self.old_expert + ".png"}, self.index),
                               (self.initial, self.index + "[missing](cursors/cursor-" + "f" * 64 + ".md)\n")):
            release = Release(initial, self.trace)
            candidate = Candidate((self.pages, {}, None), self.trace)
            candidate.read_selective_context = lambda: (index, self.pages, None)
            with self.assertRaises(Unavailable):
                recover_exact_selected_public_library(proof, alias=alias, selected=selected,
                    read_current_proof=lambda: proof, candidate=candidate, release=release)
            self.assertEqual(initial, release.assets)
            self.assertEqual([], self.trace)

    def test_owner_mode_rejects_unreviewed_input_before_oidc_and_routes_exact_selected_map(self):
        commit = "a" * 40
        alias, mapping, wire, proof = self.target()
        canonical = json.dumps(mapping, sort_keys=True, separators=(",", ":"))
        env = writer.WRITER_ID | {"GITHUB_SHA": commit, "GITHUB_WORKFLOW_SHA": commit,
                                  "GITHUB_RUN_ATTEMPT": "1", "GH_TOKEN": "ghs_fixture",
                                  "POINTIFY_LIBRARY_OPERATION": "recover-selected",
                                  "POINTIFY_LIBRARY_REVIEWED_SHA": commit,
                                  "POINTIFY_LIBRARY_REVIEWED_CREATOR": alias,
                                  "POINTIFY_LIBRARY_REVIEWED_SELECTION": canonical}
        with patch.object(writer, "open_selected_session") as session, patch.object(writer, "_open_verified_session") as whole:
            for change in ({"GITHUB_RUN_ATTEMPT": "2"}, {"GITHUB_WORKFLOW_SHA": "b" * 40},
                           {"POINTIFY_LIBRARY_REVIEWED_SHA": "b" * 40},
                           {"POINTIFY_LIBRARY_REVIEWED_CREATOR": "private-source"},
                           {"POINTIFY_LIBRARY_REVIEWED_SELECTION": canonical + " "},
                           {"POINTIFY_LIBRARY_REVIEWED_SELECTION": "{}"},
                           {"POINTIFY_LIBRARY_REVIEWED_SELECTION": canonical[:-1] + "," + canonical[1:]},
                           {"POINTIFY_LIBRARY_WAKE": "f" * 64},
                           {"POINTIFY_LIBRARY_OPERATION": "refresh-public"}, {"GITHUB_ACTOR_ID": "0"}):
                with self.assertRaises(Unavailable):
                    writer.stage_from_workflow(env | change)
            session.assert_not_called()
            whole.assert_not_called()
        with (patch.object(writer, "open_selected_session", return_value=(proof, lambda: proof)) as session,
              patch.object(writer, "_open_verified_session") as whole,
              patch.object(writer, "GitHub"), patch.object(writer, "SelectivePublicCandidate") as candidate,
              patch.object(writer, "ManagedPublicRelease") as release,
              patch.object(writer, "recover_exact_selected_public_library", return_value=(commit, 2)) as recover,
              patch.object(writer, "refresh_existing_public_library") as full):
            self.assertEqual(("selective", commit, 2), writer.stage_from_workflow(env))
            self.assertEqual(writer.AUDIENCE, session.call_args.kwargs["audience"])
            self.assertEqual(writer.WRITER_ID, session.call_args.kwargs["job_identity"])
            kwargs = recover.call_args.kwargs
            self.assertEqual(mapping, kwargs["selected"])
            self.assertEqual(alias, kwargs["alias"])
            self.assertIs(candidate.return_value, kwargs["candidate"])
            self.assertIs(release.return_value, kwargs["release"])
            self.assertEqual(proof, kwargs["read_current_proof"]())
            whole.assert_not_called()
            full.assert_not_called()

    def test_existing_fixed_bundle_failure_label_is_preserved_without_sensitive_text(self):
        env = writer.WRITER_ID | {"GITHUB_SHA": "a" * 40, "GH_TOKEN": "ghs_fixture"}
        def broken(*args, note, **kwargs):
            note("render-bundle-http")
            raise Unavailable("private redacted")
        with patch.object(writer, "_open_verified_session", side_effect=broken):
            with self.assertRaises(SystemExit) as logged:
                writer.main(env)
        self.assertIn("render-bundle-http", str(logged.exception))
        self.assertNotIn("private redacted", str(logged.exception))
