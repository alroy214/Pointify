"""Offline typed writer regressions. No real network or credentials."""
from copy import deepcopy
from io import BytesIO
from email.message import Message
import json
from unittest import TestCase
from unittest.mock import Mock, call, patch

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

    def run_stage(self, source=None, before_mutation=None):
        return writer.stage_one_current(self.raw, read_current_receipt=source or (lambda: self.receipt),
                                        candidate=self.candidate, release=self.release,
                                        before_mutation=before_mutation or (lambda: True))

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
        phase = Mock(return_value=True)
        def stage(_, *, before_mutation):
            return self.run_stage(before_mutation=before_mutation)
        self.assertEqual(writer.stage_and_request_review(env,stage=stage,review=review,phase=phase),42)
        self.assertEqual(phase.call_args_list, [call(env,self.raw,"begun"), call(env,self.raw,"mutation_started")])
        self.assertEqual([item[0] for item in self.trace],["upload","upload","stage","review"])
        mint.assert_called_once_with(env,writer.AUDIENCE)
        # Exact committed duplicate never stages or calls review again.
        files=self.candidate.staged[0]
        pages={p.rsplit("/",1)[1][:-3]:b for p,b in files.items() if "/cursors/" in p}
        creators={p:b for p,b in files.items() if "/creators/" in p}
        self.context=(files[writer.INDEX],pages,creators,files[LEDGER],files[writer.EVENT_LEDGER])
        self.trace.clear()
        self.assertIsNone(writer.stage_and_request_review(env,stage=stage,review=review,phase=phase))
        self.assertEqual(phase.call_args_list[-1], call(env,self.raw,"begun"))
        self.assertEqual(phase.call_count, 3)
        self.assertFalse(self.trace)
        mint.assert_called_once()
        denied=env|{writer.REVIEW_FLAG:"0"}
        with self.assertRaises(writer.Unavailable):
            writer.stage_and_request_review(denied,stage=lambda _:self.fail("disabled stage"),review=review,phase=phase)
        self.assertEqual(phase.call_count, 3)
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
        from current_regular_review_framing import parse_complete_receipt_response
        token = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ0ZXN0In0.Zml4dHVyZQ"
        valid = wire._json(self.response)
        def response(body, *, size=None, content_type="application/json"):
            length = str(len(body) if size is None else size).encode("ascii")
            return (b"HTTP/1.1 200 OK\r\nContent-Type: " + content_type.encode("ascii")
                    + b"\r\nContent-Length: " + length + b"\r\n\r\n" + body)
        # Raw framing now rejects headers/truncated bodies before returning any bytes.
        # These independent cases still exercise the actual parser + no-write writer boundary.
        cases = (
            ("bad header", "receipt-transport", response(valid, content_type="text/plain"), ValueError),
            ("truncated body", "receipt-transport", response(valid, size=len(valid) + 1), ValueError),
            ("invalid JSON", "receipt-json", response(b"not-json"), json.JSONDecodeError),
            ("schema", "receipt-schema", response(wire._json(self.response | {"schema": 3})), wire.Unavailable),
            ("assets", "receipt-assets", response(wire._json(self.response | {"pngSha256": "0" * 64})), wire.Unavailable),
            ("commitment", "receipt-commitment", response(wire._json(self.response | {"metadata": self.response["metadata"] | {"title": "Blue Arrow"}})), wire.Unavailable),
        )
        previous = dict(self.release.assets)
        for case, expected, frame, error in cases:
            with self.subTest(case=case, phase=expected), patch.object(wire, "post_current_receipt_raw", side_effect=lambda *_: parse_complete_receipt_response(frame)) as post:
                with self.assertRaises(error):
                    self.run_stage(lambda: wire._read_receipt(self.raw, token))
                post.assert_called_once_with(token, self.raw.encode("ascii"))
                self.assertEqual(wire.typed_failure_phase(), expected)
                self.assertFalse(self.trace)
                self.assertEqual(self.release.assets, previous)
                self.assertIsNone(self.candidate.staged)
        with patch.object(wire, "post_current_receipt_raw", side_effect=RuntimeError("private transport fixture")) as post:
            with self.assertRaises(RuntimeError):
                self.run_stage(lambda: wire._read_receipt(self.raw, token))
            post.assert_called_once_with(token, self.raw.encode("ascii"))
        self.assertEqual(wire.typed_failure_phase(), "receipt-transport")
        self.assertFalse(self.trace)
        self.assertEqual(self.release.assets, previous)
        self.assertIsNone(self.candidate.staged)

    def _workflow_env(self):
        return writer.EVENT_IDENTITY | {writer.WRITE_FLAG: "1", writer.REVIEW_FLAG: "1",
              "GITHUB_SHA": "a" * 40, "GITHUB_WORKFLOW_SHA": "a" * 40, "GITHUB_RUN_ID": "123",
              "POINTIFY_LIBRARY_EVENT": self.raw}

    def test_phase_transport_exact_existing_identity_and_response(self):
        env = self._workflow_env()
        token = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ0ZXN0In0.Zml4dHVyZQ"
        mint = Mock(return_value=token)
        for phase in ("begun", "mutation_started", "prewrite_failed"):
            def transport(req, timeout):
                self.assertEqual(req.full_url, writer.REVIEW_ENDPOINT)
                self.assertEqual(req.get_method(), "POST")
                self.assertEqual(req.headers["Authorization"], "Bearer " + token)
                self.assertEqual(json.loads(req.data), {"wire": json.loads(self.raw),
                    "source": "a" * 40, "runId": "123", "phase": phase})
                raw = b'{"status":"recorded"}'
                reply = BytesIO(raw)
                reply.status = 200
                reply.geturl = lambda: writer.REVIEW_ENDPOINT
                reply.headers = Message()
                reply.headers["Content-Type"] = "application/json"
                reply.headers["Content-Length"] = str(len(raw))
                return reply
            self.assertIs(writer.request_exact_phase(env,self.raw,phase,mint=mint,request=transport), True)
        self.assertEqual(mint.call_count, 3)
        for invalid in ("arbitrary-private", "retry", None):
            with self.assertRaises(writer.Unavailable):
                writer.request_exact_phase(env,self.raw,invalid,mint=mint,request=self.fail)
        with self.assertRaises(writer.Unavailable):
            writer.request_exact_phase(env | {"GITHUB_RUN_ID": "0"},self.raw,"begun",mint=mint,request=self.fail)
        self.assertEqual(mint.call_count, 3)
        bad = b'{"status":"recorded","unexpected":true}'
        def malformed(req, timeout):
            reply = BytesIO(bad)
            reply.status = 200
            reply.geturl = lambda: writer.REVIEW_ENDPOINT
            reply.headers = Message()
            reply.headers["Content-Type"] = "application/json"
            reply.headers["Content-Length"] = str(len(bad))
            return reply
        with self.assertRaises(writer.Unavailable):
            writer.request_exact_phase(env,self.raw,"begun",mint=mint,request=malformed)
        self.assertEqual(mint.call_count, 4)

    def test_review_transport_preserves_fixed_length_and_redacts_rejections(self):
        from contextlib import redirect_stdout
        from io import StringIO
        from http.client import HTTPResponse

        env = self._workflow_env()
        token = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ0ZXN0In0.Zml4dHVyZQ"
        body = b'{"status":"recorded"}'
        base = [("Content-Type", "application/json")]

        def fixed(payload, length=None):
            return base + [("Content-Length", str(len(payload) if length is None else length))]

        def fake_reply(headers, payload):
            reply = BytesIO(payload)
            reply.status = 200
            reply.geturl = lambda: writer.REVIEW_ENDPOINT
            reply.headers = Message()
            for key, value in headers:
                reply.headers[key] = value
            return reply

        duplicate_json = b'{"status":"recorded","status":"recorded"}'
        cases = [
            ("fixed", fixed(body), body, None),
            ("chunked", base + [("Transfer-Encoding", "chunked")], body, "chunked-framing"),
            ("missing", base, body, "content-length-count"),
            ("both", fixed(body) + [("Transfer-Encoding", "chunked")], body, "ambiguous-framing"),
            ("duplicate length", fixed(body) + [("Content-Length", "21")], body, "content-length-count"),
            ("duplicate chunked", base + [("Transfer-Encoding", "chunked")] * 2, body, "unsupported-transfer-encoding"),
            ("unsupported coding", base + [("Transfer-Encoding", "gzip, chunked")], body, "unsupported-transfer-encoding"),
            ("content encoding", fixed(body) + [("Content-Encoding", "gzip")], body, "content-encoding"),
            ("wrong media type", [("Content-Type", "text/plain"), ("Content-Length", "21")], body, "media-type"),
            ("truncated fixed", fixed(body, 22), body, "body-size"),
            ("long fixed", fixed(body, 20), body, "body-size"),
            ("oversize fixed", fixed(body, 257), body, "content-length-invalid"),
            ("invalid zero length", fixed(b""), b"", "content-length-invalid"),
            ("oversize chunked", base + [("Transfer-Encoding", "chunked")], b"x" * 257, "chunked-framing"),
            ("trailing JSON", fixed(body + b" {}"), body + b" {}", "json"),
            ("duplicate JSON", fixed(duplicate_json), duplicate_json, "json"),
            ("wrong schema", fixed(b'{"status":"other"}'), b'{"status":"other"}', "schema"),
        ]
        for label, headers, payload, reason in cases:
            with self.subTest(label=label), redirect_stdout(StringIO()) as output:
                transport = Mock(side_effect=lambda *_args, **_kwargs: fake_reply(headers, payload))
                if reason is None:
                    self.assertIs(writer.request_exact_phase(env, self.raw, "begun", mint=lambda *_: token, request=transport), True)
                    self.assertEqual(output.getvalue(), "")
                else:
                    with self.assertRaises(writer.Unavailable):
                        writer.request_exact_phase(env, self.raw, "begun", mint=lambda *_: token, request=transport)
                    self.assertEqual(output.getvalue(), "Pointify review response rejected (" + reason + ").\n")
                    self.assertNotIn(token, output.getvalue())
                self.assertEqual(transport.call_count, 1)

        class FixtureSocket:
            def __init__(self, response):
                self.response = response

            def makefile(self, *_args, **_kwargs):
                return BytesIO(self.response)

        prefix = b"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n"
        full_chunk = b"15\r\n" + body + b"\r\n"
        for label, payload in (
            ("complete", full_chunk + b"0\r\n\r\n"),
            ("complete trailer", full_chunk + b"0\r\nX-Note: test\r\n\r\n"),
            ("missing final CRLF", full_chunk + b"0\r\n"),
            ("truncated trailer", full_chunk + b"0\r\nX-Note: broken"),
            ("truncated data", b"15\r\n" + body[:10]),
        ):
            with self.subTest(real_chunked=label), redirect_stdout(StringIO()) as output:
                reply = HTTPResponse(FixtureSocket(prefix + payload))
                reply.begin()
                reply.geturl = lambda: writer.REVIEW_ENDPOINT
                reply.read = Mock(wraps=reply.read)
                transport = Mock(return_value=reply)
                with self.assertRaises(writer.Unavailable):
                    writer.request_exact_phase(env, self.raw, "begun", mint=lambda *_: token, request=transport)
                reply.read.assert_not_called()
                self.assertEqual(output.getvalue(), "Pointify review response rejected (chunked-framing).\n")
                self.assertEqual(transport.call_count, 1)

    def test_begin_and_mutation_acknowledgement_precede_public_assets_and_review(self):
        env = self._workflow_env()
        def phase(_, raw, label):
            self.assertEqual(raw,self.raw)
            self.assertFalse(any(x[0] == "upload" for x in self.trace))
            self.trace.append(("phase", label))
            return True
        def stage(_, *, before_mutation):
            return self.run_stage(before_mutation=before_mutation)
        def review(*_):
            self.trace.append(("review",))
            return 7
        self.assertEqual(writer.stage_and_request_review(env,stage=stage,review=review,phase=phase),7)
        self.assertEqual(self.trace[:2], [("phase","begun"),("phase","mutation_started")])
        self.assertEqual([item[0] for item in self.trace], ["phase","phase","upload","upload","stage","review"])

    def test_unknown_begin_no_stage_and_prewrite_failure_ack_only_once(self):
        env = self._workflow_env()
        phase = Mock(side_effect=RuntimeError("private fixture"))
        stage = Mock()
        review = Mock()
        with self.assertRaises(RuntimeError):
            writer.stage_and_request_review(env,stage=stage,review=review,phase=phase)
        phase.assert_called_once_with(env,self.raw,"begun")
        stage.assert_not_called()
        review.assert_not_called()
        for failure_ack in (True, RuntimeError("private ack fixture")):
            phase = Mock(side_effect=[True,failure_ack])
            def prewrite_failure(_, *, before_mutation):
                wire.note_typed_phase("baseline")
                raise RuntimeError("private stage fixture")
            with patch("builtins.print") as output, self.assertRaises(RuntimeError):
                writer.stage_and_request_review(env,stage=prewrite_failure,review=review,phase=phase)
            self.assertEqual(phase.call_args_list,[call(env,self.raw,"begun"),call(env,self.raw,"prewrite_failed")])
            self.assertEqual(wire.typed_failure_phase(),"baseline")
            output.assert_called_once_with("Pointify exact prewrite failure disposition " +
                ("recorded." if failure_ack is True else "unconfirmed."),flush=True)
            self.assertFalse(self.trace)
            review.assert_not_called()

    def test_unknown_mutation_barrier_or_postgrant_failure_never_ack_prewrite(self):
        env = self._workflow_env()
        review = Mock()
        def stage(_, *, before_mutation):
            return self.run_stage(before_mutation=before_mutation)
        for grant in (RuntimeError("unknown mutation response"), False, True):
            phase = Mock(side_effect=[True,grant])
            with self.subTest(grant=type(grant).__name__), patch.object(self.release,"upload_asset",side_effect=RuntimeError("upload fixture")) as upload:
                with self.assertRaises((RuntimeError, writer.Unavailable)):
                    writer.stage_and_request_review(env,stage=stage,review=review,phase=phase)
                self.assertEqual(phase.call_args_list,[call(env,self.raw,"begun"),call(env,self.raw,"mutation_started")])
                self.assertEqual(upload.call_count, 1 if grant is True else 0)
                self.assertFalse(self.trace)
                review.assert_not_called()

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
