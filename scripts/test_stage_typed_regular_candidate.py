"""Offline typed writer regressions. No real network or credentials."""
from copy import deepcopy
from unittest import TestCase
from unittest.mock import Mock, patch

import stage_typed_regular_candidate as writer
import plan_typed_regular_gallery_event as wire
from test_plan_typed_regular_gallery_event import TypedEventPlanTest
from test_refresh_managed_public_cursor_library import Candidate, Release, row
from refresh_managed_public_cursor_library import LEDGER, _ledger_text, _row_identity


class WriterTest(TestCase):
    def setUp(self):
        fixture = TypedEventPlanTest()
        fixture.setUp()
        self.raw, self.receipt, self.response = fixture.raw, fixture.receipt, fixture.response
        self.stem = fixture.meta["stem"]
        self.index = "# Library\n\n## Regular\n\nNo cursors listed in this category yet.\n\n## Expert\n\nKeep expert bytes.\n"
        self.old = "cursor-" + "f" * 64
        self.context = (self.index, {self.old: "# Untracked old page\n"}, {}, _ledger_text(17, {}), None)
        self.trace = []
        self.release = Release({self.old + ".png": row(7, self.old + ".png", b"unrelated")}, self.trace)
        self.candidate = Candidate(None, self.trace)
        self.candidate.read_event_context = lambda: self.context
        self.candidate._staging_tip = lambda: None
        self.candidate.preflight_create = Mock()

    def run_stage(self, source=None):
        return writer.stage_one_current(self.raw, read_current_receipt=source or (lambda: self.receipt),
                                        candidate=self.candidate, release=self.release)

    def test_two_exact_creates_then_staged_review_preserving_others(self):
        previous = dict(self.release.assets)
        self.assertEqual(self.run_stage(), ("b" * 40, "staged-review"))
        self.assertEqual(["upload", "upload", "stage"], [item[0] for item in self.trace])
        files, stale, retired = self.candidate.staged
        self.assertEqual(((), ()), (stale, retired))
        self.assertIn(self.stem, files[writer.INDEX])
        self.assertEqual(self.index.split("\n## Expert\n")[1], files[writer.INDEX].split("\n## Expert\n")[1])
        self.assertEqual(files[f"{writer.LIBRARY_DIR}/cursors/{self.old}.md"], self.context[1][self.old])
        self.assertEqual(previous[self.old + ".png"], self.release.assets[self.old + ".png"])
        self.assertNotIn(self.old, files[LEDGER])
        creator = writer._creator_path("a" * 32)
        self.assertIn("lunar_otter_1234", files[creator])
        self.assertIn(self.stem, files[creator])
        self.assertIn("Mint Arrow", files[writer.INDEX])
        self.assertEqual(len(writer._read_events(files[writer.EVENT_LEDGER])), 1)

    def test_duplicate_on_exact_main_never_writes(self):
        self.run_stage()
        files = self.candidate.staged[0]
        pages = {path.rsplit("/", 1)[1][:-3]: body for path, body in files.items() if "/cursors/" in path}
        creators = {path: body for path, body in files.items() if "/creators/" in path}
        self.context = (files[writer.INDEX], pages, creators, files[LEDGER], files[writer.EVENT_LEDGER])
        self.trace.clear()
        self.assertEqual(self.run_stage(), (None, "duplicate"))
        self.assertFalse(self.trace)
        # Same wake but higher logical revision is never interpreted as create/update.
        value = wire.decode_typed_event(self.raw)
        value["event"]["revision"] += 1
        self.raw = wire._json(value).decode("ascii")
        with self.assertRaises(writer.Unavailable):
            self.run_stage()
        self.assertFalse(self.trace)

    def test_stale_before_upload_and_partial_orphan_never_adopted(self):
        with self.assertRaises(writer.Unavailable):
            self.run_stage(Mock(side_effect=[self.receipt, (b"changed", b"a", b"b")]))
        self.assertFalse(self.trace)
        self.release.assets[self.stem + ".png"] = row(8, self.stem + ".png", self.receipt[1])
        with self.assertRaises(writer.Unavailable):
            self.run_stage()
        self.assertFalse(self.trace)
        self.assertIsNone(self.candidate.staged)

    def test_source_drift_after_first_upload_stops_no_docs_or_deletion(self):
        def source():
            if self.trace:
                raise writer.Unavailable()
            return self.receipt
        with self.assertRaises(writer.Unavailable):
            self.run_stage(source)
        self.assertEqual(["upload"], [item[0] for item in self.trace])
        self.assertIsNone(self.candidate.staged)
        self.trace.clear()
        with self.assertRaises(writer.Unavailable):
            self.run_stage()
        self.assertFalse(self.trace)

    def _bridge_receipt(self, display):
        response = deepcopy(self.response)
        event = deepcopy(response["event"])
        alias, pid = writer.BRIDGE_ALIAS, "b" * 32
        response["metadata"].update(creatorAlias=alias, creatorName=display)
        event["wake"] = wire._hash({"domain": "pointify-public-regular-event-v2", "creatorAlias": alias, "publicationId": pid})
        event["commitment"] = wire._hash({"domain": "pointify-gallery-content-v2", "kind": "regular",
              "png": response["pngSha256"], "recipeOrProfile": response["profileSha256"],
              "publicMetadata": wire._hash(response["metadata"])})
        response.update(event=event, locator=event["wake"])
        self.raw = wire._json({"creatorAlias": alias, "publicationId": pid, "event": event}).decode("ascii")
        self.receipt = wire.validate_receipt(self.raw, response)

    def test_exact_historical_bridge_preserves_reserved_block_and_expert(self):
        self._bridge_receipt("@" + writer.BRIDGE_NAME)
        path = writer._creator_path(writer.BRIDGE_ALIAS)
        present = ("# pixel_otter_0260\n\n## Regular\n\n<!-- pointify-reviewed-original-trio:start -->\n\n"
                   "No cursors listed in this category yet.\n\n<!-- pointify-reviewed-original-trio:end -->\n\n## Expert\n\nOriginal bytes\n")
        self.context = (*self.context[:2], {path: present}, *self.context[3:])
        self.run_stage()
        result = self.candidate.staged[0][path]
        self.assertIn(present.split("\n## Expert\n")[0], result)
        self.assertTrue(result.endswith("## Expert\n\nOriginal bytes\n"))
        self.assertIn(self.stem, result)
        self.assertNotIn("creator_" + writer.BRIDGE_ALIAS, self.candidate.staged[0][writer.INDEX])

    def test_wrong_bridge_name_or_legacy_collision_never_uploads(self):
        legacy = f"{writer.LIBRARY_DIR}/creators/lunar_otter_1234/README.md"
        self.context = (*self.context[:2], {legacy: "# lunar_otter_1234\n"}, *self.context[3:])
        with self.assertRaises(writer.Unavailable):
            self.run_stage()
        self._bridge_receipt("@swift_fox_0001")
        with self.assertRaises(writer.Unavailable):
            self.run_stage()
        self.assertFalse(self.trace)

    def test_writer_is_default_off_and_exact_branch_only(self):
        with patch.object(writer, "_mint_job_token") as mint:
            with self.assertRaises(writer.Unavailable):
                writer.stage_from_workflow({})
            mint.assert_not_called()
        client = Mock()
        main, wake, commit = "a" * 40, "b" * 64, "c" * 40
        sink = writer.TypedEventCandidate(client, main, wake)
        ref = "refs/heads/automation/community-typed-event-" + main + "-" + wake
        client.call.side_effect = [[], {"ref": ref}, {"ref": ref, "object": {"type": "commit", "sha": commit}}]
        sink._publish_candidate(None, commit)
        self.assertEqual(client.call.call_args_list[1].args, ("POST", "/git/refs"))
        self.assertEqual(client.call.call_args_list[1].kwargs["data"], {"ref": ref, "sha": commit})
        with self.assertRaises(writer.Unavailable):
            sink._publish_candidate("d" * 40, commit)


    def test_retirement_plan_requires_exact_typed_incarnation_and_unchanged_pairs(self):
        from plan_typed_regular_retirement import plan_retirement
        self.run_stage()
        files = self.candidate.staged[0]
        pages = {path.rsplit("/", 1)[1][:-3]: body for path, body in files.items() if "/cursors/" in path}
        creators = {path: body for path, body in files.items() if "/creators/" in path}
        context = (files[writer.INDEX], pages, creators, files[LEDGER], files[writer.EVENT_LEDGER])
        inventory = dict(_row_identity(item) for item in self.release.assets.values())
        main = "a" * 40
        baseline = main, context, 17, inventory
        current = wire.decode_typed_event(self.raw)
        event = current["event"] | {"visibility":"retired", "commitment":None,
                                    "revision":current["event"]["revision"]+1, "fence":"e"*64}
        retired_wire = current | {"event":event}
        raw = wire._json(retired_wire).decode("ascii")
        proof = {"schema":2, "kind":"retired-regular-event", "locator":event["wake"], "event":event, "stem":self.stem}
        assets = dict(zip(writer._names(self.stem), self.receipt[1:]))
        self.trace.clear()
        read = Mock(side_effect=lambda rid, name, asset_id: assets[name] if rid == 17 and inventory[name][0] == asset_id else b"")
        source = Mock(return_value=proof)
        base = Mock(return_value=baseline)
        with self.assertRaises(writer.Unavailable):
            plan_retirement(raw, source, base, read)
        source.assert_not_called(); base.assert_not_called(); read.assert_not_called()
        plan = plan_retirement(raw, source, base, read, expected_main=main, enabled=True)
        self.assertEqual(plan.main_sha, main)
        self.assertEqual(plan.stem, self.stem)
        self.assertEqual(plan.wake, event["wake"])
        self.assertEqual(plan.revision, plan.prior_revision + 1)
        self.assertEqual(plan.pair, tuple((name, inventory[name]) for name in writer._names(self.stem)))
        self.assertEqual(source.call_count, 3)
        self.assertEqual(base.call_count, 2)
        self.assertEqual(read.call_count, 2)
        self.assertFalse(self.trace)
        # Reused slot, same wake but different stable-derived stem is never removal authority.
        with self.assertRaises(writer.Unavailable):
            plan_retirement(raw, lambda:proof | {"stem":self.old}, base, read, expected_main=main, enabled=True)
        # Current, equal/older retired revisions, absent prior, wrong asset identity/bytes and source drift fail.
        for revision in (current["event"]["revision"], max(1, current["event"]["revision"]-1)):
            value = event | {"revision":revision}
            with self.assertRaises(writer.Unavailable):
                plan_retirement(wire._json(retired_wire | {"event":value}).decode("ascii"),
                                lambda:proof | {"event":value}, base, read, expected_main=main, enabled=True)
        with self.assertRaises(writer.Unavailable):
            plan_retirement(self.raw, source, base, read, expected_main=main, enabled=True)
        absent = (*context[:-1], writer._event_text({}))
        with self.assertRaises(writer.Unavailable):
            plan_retirement(raw, source, lambda:(main, absent, 17, inventory), read, expected_main=main, enabled=True)
        name = writer._names(self.stem)[0]
        bad_identity = (9999, *inventory[name][1:])
        with self.assertRaises(writer.Unavailable):
            plan_retirement(raw, source, lambda:(main, context, 17, inventory | {name:bad_identity}), read, expected_main=main, enabled=True)
        with self.assertRaises(writer.Unavailable):
            plan_retirement(raw, source, base, lambda *_:b"bad bytes", expected_main=main, enabled=True)
        with self.assertRaises(writer.Unavailable):
            plan_retirement(raw, Mock(side_effect=[proof, proof | {"stem":self.old}]), base, read, expected_main=main, enabled=True)
        with self.assertRaises(writer.Unavailable):
            plan_retirement(raw, source, Mock(side_effect=[baseline,(main,context,18,inventory)]), read, expected_main=main, enabled=True)
        with self.assertRaises(writer.Unavailable):
            plan_retirement(raw, source, base, read, expected_main="b"*40, enabled=True)
        with self.assertRaises(writer.Unavailable):
            plan_retirement(raw, source, Mock(side_effect=[baseline,("b"*40,context,17,inventory)]), read, expected_main=main, enabled=True)
        self.assertFalse(self.trace)


if __name__ == "__main__":
    import unittest
    unittest.main()
