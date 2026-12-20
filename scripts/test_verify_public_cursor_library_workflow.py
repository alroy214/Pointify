"""Synthetic fixed-origin workflow transport tests. No external requests."""
from io import BytesIO
from email.message import Message
import json
import unittest
from unittest.mock import patch

from library_release_assets import Unavailable
from test_read_public_cursor_library import Fixture, canonical
import verify_public_cursor_library_workflow as proof


class Response(BytesIO):
    status = 200

    def __init__(self, url, raw, content_type, *, length=True, encoding=None):
        super().__init__(raw)
        self.url = url
        self.headers = Message()
        self.headers["Content-Type"] = content_type
        if length:
            self.headers["Content-Length"] = str(len(raw))
        if encoding is not None:
            self.headers["Content-Encoding"] = encoding

    def geturl(self):
        return self.url


class WorkflowProofTests(unittest.TestCase):
    def test_exact_contract_and_job_scope_no_artifacts(self):
        fixture = Fixture()
        calls = []

        def open_request(request, *, timeout):
            self.assertLessEqual(timeout, 10)
            self.assertEqual("Bearer fixture.signed.jwt", request.get_header("Authorization"))
            url, method = request.full_url, request.get_method()
            calls.append(url)
            if url == proof._MANIFEST:
                self.assertEqual(("GET", None), (method, request.data))
                return Response(url, canonical(fixture.data), "application/json")
            data = json.loads(request.data)
            self.assertEqual("POST", method)
            self.assertEqual(fixture.revision, data["revision"])
            if url == proof._CATALOG:
                self.assertEqual({"revision"}, data.keys())
                regular, expert = fixture.sources
                return Response(url, canonical({"schema": 1, "revision": fixture.revision,
                                                "regular": regular, "expert": expert}), "application/json")
            self.assertEqual(proof._ASSET, url)
            self.assertEqual({"revision", "file", "sha256"}, data.keys())
            declared = next(row for row in fixture.data["assets"] if row["file"] == data["file"])
            self.assertEqual(declared["sha256"], data["sha256"])
            return Response(url, fixture.assets[data["file"]], "application/octet-stream")

        with patch.object(proof, "build_opener") as opener, patch.object(proof, "_mint_job_token") as mint:
            opener.return_value.open.side_effect = open_request
            mint.return_value = "fixture.signed.jwt"
            env = dict(proof._EXPECTED)
            self.assertEqual((1, 1, 4), proof.verify_from_workflow(env))
            mint.assert_called_once_with(env, proof.AUDIENCE)
            self.assertEqual([proof._MANIFEST, proof._CATALOG, *[proof._ASSET] * 4, proof._MANIFEST], calls)
            for name, invalid in (("GITHUB_REF", "refs/heads/review"), ("GITHUB_EVENT_NAME", "pull_request"),
                                  ("GITHUB_WORKFLOW_REF", "unrelated"), ("RUNNER_ENVIRONMENT", "self-hosted")):
                with self.assertRaises(Unavailable):
                    proof.verify_from_workflow(env | {name: invalid})
            self.assertEqual(1, mint.call_count)

    def test_reject_redirect_oversize_encoding_and_binary_length(self):
        attempts = [
            Response("https://example.invalid", b"{}", "application/json"),
            Response(proof._MANIFEST, b"oversize", "application/json", length=False),
            Response(proof._MANIFEST, b"{}", "application/json", encoding="gzip"),
        ]
        with patch.object(proof, "build_opener") as opener:
            opener.return_value.open.side_effect = attempts
            for _ in attempts:
                with self.assertRaises(Unavailable):
                    proof._fetch(proof._MANIFEST, lambda: "fixture.signed.jwt", max_bytes=2, timeout=1)
            opener.return_value.open.side_effect = None
            opener.return_value.open.return_value = Response(proof._ASSET, b"x", "application/octet-stream", length=False)
            with self.assertRaises(Unavailable):
                proof._fetch(proof._ASSET, lambda: "fixture.signed.jwt", payload={"revision": "fixture"},
                             binary=True, max_bytes=1, timeout=1)
