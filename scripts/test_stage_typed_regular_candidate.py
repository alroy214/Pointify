"""Offline typed writer regressions. No real network or credentials."""
from copy import deepcopy
from io import BytesIO
from email.message import Message
import json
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

    def test_protected_current_stage_to_exact_review_and_duplicate(self):
        env=writer.EVENT_IDENTITY|{writer.WRITE_FLAG:"1",writer.REVIEW_FLAG:"1",
             "GITHUB_SHA":"a"*40,"GITHUB_WORKFLOW_SHA":"a"*40,"GITHUB_RUN_ID":"123",
             "POINTIFY_LIBRARY_EVENT":self.raw}
        fake_jwt="eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ0ZXN0In0.Zml4dHVyZQ"
        def transport(req,timeout):
            self.trace.append(("review",req.get_method()))
            self.assertEqual(req.full_url,writer.REVIEW_ENDPOINT)
            self.assertEqual(req.headers["Authorization"],"Bearer "+fake_jwt)
            self.assertEqual(json.loads(req.data),{"wire":json.loads(self.raw),"source":"a"*40,"commit":"b"*40,"runId":"123"})
            raw=b'{"status":"review_created","number":42}'
            response=BytesIO(raw)
            response.status=200
            response.geturl=lambda:writer.REVIEW_ENDPOINT
            response.headers=Message()
            response.headers["Content-Type"]="application/json"
            response.headers["Content-Length"]=str(len(raw))
            return response
        mint=Mock(return_value=fake_jwt)
        def review(e,raw,commit):
            return writer.request_exact_review(e,raw,commit,mint=mint,request=transport)
        self.assertEqual(writer.stage_and_request_review(env,stage=lambda _:self.run_stage(),review=review),42)
        self.assertEqual([item[0] for item in self.trace],["upload","upload","stage","review"])
        mint.assert_called_once_with(env,writer.AUDIENCE)
        # Exact committed duplicate never stages or calls review again.
        files=self.candidate.staged[0]
        pages={p.rsplit("/",1)[1][:-3]:b for p,b in files.items() if "/cursors/" in p}
        creators={p:b for p,b in files.items() if "/creators/" in p}
        self.context=(files[writer.INDEX],pages,creators,files[LEDGER],files[writer.EVENT_LEDGER])
        self.trace.clear()
        self.assertIsNone(writer.stage_and_request_review(env,stage=lambda _:self.run_stage(),review=review))
        self.assertFalse(self.trace)
        mint.assert_called_once()
        denied=env|{writer.REVIEW_FLAG:"0"}
        with self.assertRaises(writer.Unavailable):
            writer.stage_and_request_review(denied,stage=lambda _:self.fail("disabled stage"),review=review)
        with self.assertRaises(writer.Unavailable):
            writer.request_exact_review(env|{"GITHUB_WORKFLOW_SHA":"d"*40},self.raw,"b"*40,mint=mint,request=transport)
        mint.assert_called_once()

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

    def test_preupload_failures_report_only_bounded_phase_and_do_not_write(self):
        private = "private fixture bearer and event values"
        previous = dict(self.release.assets)
        for label, target, method in (
            ("baseline", self.candidate, "read_event_context"),
            ("release-inventory", self.release, "list_assets"),
            ("preflight", self.candidate, "preflight_create"),
        ):
            with self.subTest(label=label), patch.object(target, method, side_effect=RuntimeError(private)):
                with self.assertRaises(RuntimeError):
                    self.run_stage()
                self.assertEqual(wire.typed_failure_phase(), label)
                self.assertNotIn(private, wire.typed_failure_phase())
                self.assertFalse(self.trace)
                self.assertEqual(self.release.assets, previous)
                self.assertIsNone(self.candidate.staged)
        with self.assertRaises(writer.Unavailable):
            self.run_stage(Mock(side_effect=[self.receipt, (b"changed", b"a", b"b")]))
        self.assertEqual(wire.typed_failure_phase(), "fresh")
        self.assertFalse(self.trace)
        self.release.assets[self.stem + ".png"] = row(8, self.stem + ".png", self.receipt[1])
        with self.assertRaises(writer.Unavailable):
            self.run_stage()
        self.assertEqual(wire.typed_failure_phase(), "plan")
        self.assertFalse(self.trace)
        self.assertIsNone(self.candidate.staged)
        wire.note_typed_phase(private)
        self.assertEqual(wire.typed_failure_phase(), "unexpected")

    def test_receipt_failure_phases_never_reach_any_write(self):
        token = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ0ZXN0In0.Zml4dHVyZQ"
        valid = wire._json(self.response)
        def response(body, *, size=None, content_type="application/json"):
            reply = BytesIO(body)
            reply.status = 200
            reply.geturl = lambda: wire.ENDPOINT
            reply.headers = Message()
            reply.headers["Content-Type"] = content_type
            reply.headers["Content-Length"] = str(len(body) if size is None else size)
            return reply
        cases = (
            ("receipt-headers", response(valid, content_type="text/plain"), wire.Unavailable),
            ("receipt-body", response(valid, size=len(valid) + 1), wire.Unavailable),
            ("receipt-json", response(b"not-json"), json.JSONDecodeError),
            ("receipt-schema", response(wire._json(self.response | {"schema": 3})), wire.Unavailable),
            ("receipt-assets", response(wire._json(self.response | {"pngSha256": "0" * 64})), wire.Unavailable),
            ("receipt-commitment", response(wire._json(self.response | {"metadata": self.response["metadata"] | {"title": "Blue Arrow"}})), wire.Unavailable),
        )
        previous = dict(self.release.assets)
        for expected, reply, error in cases:
            with self.subTest(phase=expected), patch.object(wire, "build_opener", return_value=Mock(open=Mock(return_value=reply))):
                with self.assertRaises(error):
                    self.run_stage(lambda: wire._read_receipt(self.raw, token))
                self.assertEqual(wire.typed_failure_phase(), expected)
                self.assertFalse(self.trace)
                self.assertEqual(self.release.assets, previous)
                self.assertIsNone(self.candidate.staged)
        with patch.object(wire, "build_opener", side_effect=RuntimeError("private transport fixture")):
            with self.assertRaises(RuntimeError):
                self.run_stage(lambda: wire._read_receipt(self.raw, token))
        self.assertEqual(wire.typed_failure_phase(), "receipt-transport")
        self.assertFalse(self.trace)
        self.assertIsNone(self.candidate.staged)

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


if __name__ == "__main__":
    import unittest
    unittest.main()
