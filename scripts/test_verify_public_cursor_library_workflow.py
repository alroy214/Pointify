"""Offline streaming workflow transport fixtures; never do an external request."""
from email.message import Message
from io import BytesIO
import unittest
from unittest.mock import patch

from library_release_assets import Unavailable, _manifest
from test_read_public_cursor_library import Fixture, canonical
import verify_public_cursor_library_workflow as proof


def frame(fixture, *, manifest=None, catalog=None, asset_body=None):
    raw_manifest = canonical(fixture.data) if manifest is None else manifest
    regular, expert = fixture.sources
    raw_catalog = canonical({"schema": 1, "revision": fixture.revision, "regular": regular, "expert": expert})
    if catalog is not None:
        raw_catalog = catalog
    if asset_body is None:
        asset_body = b"".join(fixture.assets[row["file"]] for row in fixture.data["assets"])
    header = b"POINTIFY-LIBRARY/1\n"
    return header + len(raw_manifest).to_bytes(4, "big") + raw_manifest + len(raw_catalog).to_bytes(4, "big") + raw_catalog + asset_body


class Response(BytesIO):
    status = 200

    def __init__(self, url, raw, content, *, length=None, encoding=None):
        super().__init__(raw)
        self.url = url
        self.headers = Message()
        self.headers["Content-Type"] = content
        if length != "":
            self.headers["Content-Length"] = str(len(raw) if length is None else length)
        if encoding is not None:
            self.headers["Content-Encoding"] = encoding

    def geturl(self):
        return self.url

    def read1(self, amount):
        if not 1 <= amount <= 65_536:
            raise AssertionError("request tried to read beyond one bounded chunk")
        return super().read1(min(amount, 3))  # split headers, metadata and individual assets


class WorkflowBundleTests(unittest.TestCase):
    def run_with(self, bundle, fresh, *, bundle_length=None, bundle_url=proof._BUNDLE, encoding=None,
                 fresh_length=None, transfer_encoding=None):
        calls = []

        def open_request(request, *, timeout):
            self.assertLessEqual(timeout, 55)
            self.assertEqual("Bearer fixture.signed.jwt", request.get_header("Authorization"))
            self.assertEqual(("GET", None), (request.get_method(), request.data))
            calls.append(request.full_url)
            if request.full_url == proof._BUNDLE:
                return Response(bundle_url, bundle, "application/octet-stream", length=bundle_length, encoding=encoding)
            reply = Response(proof._MANIFEST, fresh, "application/json", length=fresh_length)
            if transfer_encoding is not None:
                reply.headers["Transfer-Encoding"] = transfer_encoding
            return reply

        with patch.object(proof, "build_opener") as opener, patch.object(proof, "_mint_job_token") as mint:
            opener.return_value.open.side_effect = open_request
            mint.return_value = "fixture.signed.jwt"
            env = dict(proof._EXPECTED)
            result = proof.verify_from_workflow(env)
            mint.assert_called_once_with(env, proof.AUDIENCE)
            self.assertEqual([proof._BUNDLE, proof._MANIFEST], calls)
            return result

    def test_streams_split_metadata_and_bytes_then_checks_current_manifest(self):
        fixture = Fixture()
        self.assertEqual(64_700_027, proof._MAX_BUNDLE)
        self.assertEqual((1, 1, 4), self.run_with(frame(fixture), canonical(fixture.data)))

    def test_accepts_exact_manifest_without_length_with_or_without_chunked_framing(self):
        fixture = Fixture()
        wire, fresh = frame(fixture), canonical(fixture.data)
        for framing in (None, "chunked"):
            with self.subTest(framing=framing):
                self.assertEqual((1, 1, 4), self.run_with(wire, fresh, fresh_length="", transfer_encoding=framing))

    def test_absent_length_is_still_bounded_and_requires_exact_manifest(self):
        fixture = Fixture()
        wire = frame(fixture)
        variants = (
            (b"", "short-body"),
            (b"x" * (proof.MAX_MANIFEST_BYTES + 1), "content-length"),
            (b"{}", "invalid"),
            (canonical(fixture.data | {"revision": "a" * 64}), "revision-changed"),
            (canonical(fixture.data | {"assets": [row | {"bytes": row["bytes"] + 1}
                                                  for row in fixture.data["assets"]]}),
             "same-revision-different-bytes"),
        )
        for body, reason in variants:
            with self.subTest(reason=reason):
                notes = []
                responses = [Response(proof._BUNDLE, wire, "application/octet-stream"),
                             Response(proof._MANIFEST, body, "application/json", length="")]
                with patch.object(proof, "build_opener") as opener, patch.object(proof, "_mint_job_token") as mint:
                    opener.return_value.open.side_effect = responses
                    mint.return_value = "fixture.signed.jwt"
                    with self.assertRaises(Unavailable):
                        proof._open_verified_session(dict(proof._EXPECTED), capture=True, note=notes.append)
                self.assertEqual("render-manifest-" + reason, notes[-1])

    def test_optional_snapshot_reuses_one_stream_but_requires_fresh_proof_every_time(self):
        fixture = Fixture()
        wire, manifest = frame(fixture), canonical(fixture.data)
        requests = []
        stale = False

        def open_request(req, **_):
            requests.append(req.full_url)
            if req.full_url == proof._BUNDLE:
                return Response(proof._BUNDLE, wire, "application/octet-stream")
            reply = b"{}" if stale else manifest
            return Response(proof._MANIFEST, reply, "application/json")

        with patch.object(proof, "build_opener") as opener, patch.object(proof, "_mint_job_token") as mint:
            opener.return_value.open.side_effect = open_request
            mint.return_value = "fixture.signed.jwt"
            snapshot = proof.capture_library_snapshot_from_workflow(dict(proof._EXPECTED))
            regular, expert, assets = snapshot()
            regular["rows"].clear()
            assets.clear()
            revision, _, still_verified = _manifest(snapshot)
            self.assertEqual(fixture.revision, revision)
            self.assertEqual(fixture.assets, still_verified)
            stale = True
            with self.assertRaises(Unavailable):
                snapshot()
            stale = False  # A superseded capture can never revive or issue more reads.
            with self.assertRaises(Unavailable):
                snapshot()
            self.assertEqual([proof._BUNDLE] + [proof._MANIFEST] * 4, requests)
            self.assertEqual(1, mint.call_count)

    def test_rejects_excess_short_wrong_hash_invalid_metadata_or_revision_change(self):
        fixture = Fixture()
        wire, manifest = frame(fixture), canonical(fixture.data)
        corrupt = wire[:-1] + bytes([wire[-1] ^ 1])
        for changed, fresh, length in (
            (wire + b"x", manifest, None),
            (wire[:-1], manifest, len(wire)),
            (corrupt, manifest, None),
            (wire, b"{}", None),
            (frame(fixture, manifest=b"{}"), manifest, None),
            (frame(fixture, catalog=canonical({"revision": fixture.revision, "schema": 1,
                                             "privateOwner": "synthetic"})), manifest, None),
            (wire, manifest, ""),
            (wire, manifest, proof._MAX_BUNDLE + 1),
        ):
            with self.assertRaises(Unavailable):
                self.run_with(changed, fresh, bundle_length=length)

    def test_rejects_redirect_or_encoded_stream_and_wrong_job_before_mint(self):
        fixture = Fixture()
        with self.assertRaises(Unavailable):
            self.run_with(frame(fixture), canonical(fixture.data), bundle_url="https://example.invalid")
        with self.assertRaises(Unavailable):
            self.run_with(frame(fixture), canonical(fixture.data), encoding="gzip")
        with patch.object(proof, "_mint_job_token") as mint:
            for name, invalid in (("GITHUB_REF", "refs/heads/review"), ("GITHUB_EVENT_NAME", "pull_request"),
                                  ("GITHUB_WORKFLOW_REF", "unrelated"), ("RUNNER_ENVIRONMENT", "self-hosted")):
                with self.assertRaises(Unavailable):
                    proof.verify_from_workflow(dict(proof._EXPECTED) | {name: invalid})
            mint.assert_not_called()

    def test_fresh_manifest_distinguishes_origin_headers_transport_and_byte_validation(self):
        fixture = Fixture()
        wire, good = frame(fixture), canonical(fixture.data)
        changed = canonical(fixture.data | {"revision": "a" * 64})
        altered_assets = [item | {"bytes": item["bytes"] + 1} for item in fixture.data["assets"]]
        same_rev = canonical(fixture.data | {"assets": altered_assets})
        duplicate = Response(proof._MANIFEST, good, "application/json")
        duplicate.headers["Content-Length"] = str(len(good))
        conflicting = Response(proof._MANIFEST, good, "application/json")
        conflicting.headers["Transfer-Encoding"] = "chunked"
        unsupported = Response(proof._MANIFEST, good, "application/json", length="")
        unsupported.headers["Transfer-Encoding"] = "gzip, chunked"
        cases = [
            ("content-length", duplicate),
            ("content-length", conflicting),
            ("content-length", unsupported),
            ("content-length", Response(proof._MANIFEST, good, "application/json", length="17, 17")),
            ("content-length", Response(proof._MANIFEST, good, "application/json", length=0)),
            ("content-encoding", Response(proof._MANIFEST, good, "application/json", encoding="gzip")),
            ("content-type", Response(proof._MANIFEST, good, "application/octet-stream")),
            ("url", Response("https://different.invalid", good, "application/json")),
            ("short-body", Response(proof._MANIFEST, good[:-1], "application/json", length=len(good))),
            ("trailing-body", Response(proof._MANIFEST, good + b"x", "application/json", length=len(good))),
            ("invalid", Response(proof._MANIFEST, b"{}", "application/json")),
            ("revision-changed", Response(proof._MANIFEST, changed, "application/json")),
            ("same-revision-different-bytes", Response(proof._MANIFEST, same_rev, "application/json")),
            ("timeout", TimeoutError("fake sensitive upstream detail")),
            ("transport", OSError("fake sensitive upstream detail")),
        ]
        for reason, fresh in cases:
            with self.subTest(reason=reason):
                notes = []
                responses = [Response(proof._BUNDLE, wire, "application/octet-stream"), fresh]
                with patch.object(proof, "build_opener") as opener, patch.object(proof, "_mint_job_token") as mint:
                    opener.return_value.open.side_effect = responses
                    mint.return_value = "fixture.signed.jwt"
                    with self.assertRaises(Unavailable) as raised:
                        proof._open_verified_session(dict(proof._EXPECTED), capture=True, note=notes.append)
                self.assertEqual("render-manifest-" + reason, notes[-1])
                self.assertNotIn("sensitive", str(raised.exception))

    def test_read_proof_failure_reports_only_fixed_stage_and_stays_fail_closed(self):
        fixture = Fixture()
        wire, manifest = frame(fixture), canonical(fixture.data)
        good_bundle = lambda: Response(proof._BUNDLE, wire, "application/octet-stream")
        cases = (
            ("workflow-identity", {"GITHUB_REF": "private synthetic detail"}, None, []),
            ("oidc-request", {}, OSError("private synthetic detail"), []),
            ("render-bundle-token", {}, "invalid token", []),
            ("render-bundle-timeout", {}, None, [TimeoutError("private synthetic detail")]),
            ("render-bundle-transport", {}, None, [OSError("private synthetic detail")]),
            ("render-bundle-url", {}, None, [Response("https://example.invalid", wire, "application/octet-stream")]),
            ("render-bundle-content-type", {}, None, [Response(proof._BUNDLE, wire, "application/json")]),
            ("render-bundle-content-length", {}, None, [Response(proof._BUNDLE, wire, "application/octet-stream", length="")]),
            ("render-bundle-payload", {}, None, [Response(proof._BUNDLE, b"invalid private synthetic detail", "application/octet-stream")]),
            ("render-manifest-invalid", {}, None, [good_bundle(), Response(proof._MANIFEST, b"{}", "application/json")]),
        )
        for stage, override, token, replies in cases:
            with self.subTest(stage=stage):
                with patch.object(proof, "build_opener") as opener, patch.object(proof, "_mint_job_token") as mint, patch("builtins.print") as printed:
                    if isinstance(token, Exception):
                        mint.side_effect = token
                    else:
                        mint.return_value = token or "fixture.signed.jwt"
                    opener.return_value.open.side_effect = replies
                    with self.assertRaises(SystemExit) as raised:
                        proof.main(dict(proof._EXPECTED) | override)
                    self.assertEqual("Complete cursor-library proof unavailable. No publication or artifact was written.", str(raised.exception))
                    printed.assert_called_once_with("Cursor-library proof failed at: " + stage)
                    self.assertEqual(len(replies), opener.return_value.open.call_count)
                    if stage == "workflow-identity":
                        mint.assert_not_called()
