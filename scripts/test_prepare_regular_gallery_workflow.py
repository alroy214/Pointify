from contextlib import nullcontext, redirect_stdout
from email.message import Message
from io import BytesIO, StringIO
import json
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit

from firebase_gallery_catalog import Unavailable
import prepare_regular_gallery_workflow as workflow
from regular_render_gallery_preflight import RegularPreflight

STABLE = "a" * 64
ENV = {
    "GITHUB_REPOSITORY": workflow.REPO, "GITHUB_REPOSITORY_ID": workflow.REPO_ID,
    "GITHUB_REF": workflow.REF, "GITHUB_WORKFLOW_REF": workflow.WORKFLOW_REF,
    "GITHUB_EVENT_NAME": "workflow_dispatch", "RUNNER_ENVIRONMENT": "github-hosted",
    "GALLERY_KIND": "regular", "GALLERY_SELECTOR": STABLE,
    "ACTIONS_ID_TOKEN_REQUEST_URL": "https://pipelines.fixture.actions.githubusercontent.com/private/oidctoken?api-version=7.1",
    "ACTIONS_ID_TOKEN_REQUEST_TOKEN": "synthetic-fixture-only",
}


class Reply(BytesIO):
    status = 200

    def __init__(self, url):
        super().__init__(b'{"value":"synthetic.jwt.fixture"}')
        self.url = url
        self.headers = Message()
        self.headers["Content-Type"] = "application/json"

    def geturl(self):
        return self.url


class RegularWorkflowTests(unittest.TestCase):
    def test_wrong_ref_event_family_repo_or_selector_never_requests_a_token(self):
        for key, value in (
            ("GITHUB_REF", "refs/pull/17/merge"),
            ("GITHUB_REPOSITORY_ID", "1"),
            ("GITHUB_EVENT_NAME", "pull_request"),
            ("GITHUB_WORKFLOW_REF", "different"),
            ("GALLERY_KIND", "expert"),
            ("GALLERY_SELECTOR", "invalid"),
        ):
            with patch.object(workflow, "_request_token") as mint, self.assertRaises(Unavailable):
                workflow.prepare_from_workflow(ENV | {key: value})
            mint.assert_not_called()

    def test_exact_typed_entry_uses_one_job_token_for_all_three_requests(self):
        pair = RegularPreflight("current", b"stored png", b"stored profile")

        def next_stage(stable, get_token):
            self.assertEqual(STABLE, stable)
            for _ in range(3):
                self.assertEqual("synthetic.jwt.fixture", get_token(workflow.AUDIENCE))
            return pair

        def open_request(req, timeout):
            self.assertEqual(4, timeout)
            self.assertEqual({"api-version": ["7.1"], "audience": [workflow.AUDIENCE]},
                             parse_qs(urlsplit(req.full_url).query))
            return Reply(req.full_url)

        with patch.object(workflow, "prepare_current_regular_gallery_event", side_effect=next_stage), \
                patch.object(workflow, "build_opener") as opener:
            opener.return_value.open.side_effect = open_request
            self.assertIs(pair, workflow.prepare_from_workflow(ENV))
        opener.return_value.open.assert_called_once()

    def test_opaque_provider_paths_keep_exact_origin_and_query(self):
        for path in ("/_apis/distributedtask/hubs/build/plans/id/jobs/id/token",
                     "/_services/actions/oidc/v2/request-id/"):
            with self.subTest(path=path), patch.object(workflow, "build_opener") as opener:
                def reply(req, timeout):
                    self.assertEqual("vstoken.actions.githubusercontent.com", urlsplit(req.full_url).hostname)
                    self.assertEqual(path, urlsplit(req.full_url).path)
                    self.assertEqual({"source": ["job"], "audience": [workflow.AUDIENCE]},
                                     parse_qs(urlsplit(req.full_url).query))
                    return Reply(req.full_url)
                opener.return_value.open.side_effect = reply
                url = "https://vstoken.actions.githubusercontent.com" + path + "?source=job"
                self.assertEqual("synthetic.jwt.fixture",
                                 workflow._request_token(ENV | {"ACTIONS_ID_TOKEN_REQUEST_URL": url}, workflow.AUDIENCE))

    def test_origin_root_and_safe_encoded_provider_segments(self):
        for supplied, expected in (
            ("", "/"), ("/", "/"), ("/api/space%20char/key%40v2/%E2%82%AC", "/api/space%20char/key%40v2/%E2%82%AC"),
        ):
            with self.subTest(supplied=supplied), patch.object(workflow, "build_opener") as opener:
                def response(req, timeout):
                    self.assertEqual(urlsplit(req.full_url).path, expected)
                    self.assertEqual({"source": ["job"], "audience": [workflow.AUDIENCE]},
                                     parse_qs(urlsplit(req.full_url).query))
                    return Reply(req.full_url)
                opener.return_value.open.side_effect = response
                endpoint = "https://vstoken.actions.githubusercontent.com" + supplied + "?source=job"
                self.assertEqual("synthetic.jwt.fixture",
                                 workflow._request_token(ENV | {"ACTIONS_ID_TOKEN_REQUEST_URL": endpoint}, workflow.AUDIENCE))

    def test_hostile_and_noncanonical_provider_paths_never_send_token(self):
        for path in ("/safe/../target", "/safe/./target", "//other.invalid/p",
                     "/safe/%2e%2e/target", "/safe/%2Ftarget", "/safe/%5cother", "/%252e%252e/", "/%3Faudience=x",
                     "/%23fragment", "/%00token", "/%0Atoken", "/%7Ftoken", "/%C2%85", "/%EF%BC%8F", "/%FF", "/%broken",
                     "/safe\\other", "/safe\nother", "/safe/ /other", "/" + "a" * 2048):
            with self.subTest(path=path), patch.object(workflow, "build_opener") as opener:
                with self.assertRaises(Unavailable):
                    url = "https://vstoken.actions.githubusercontent.com" + path
                    workflow._request_token(ENV | {"ACTIONS_ID_TOKEN_REQUEST_URL": url}, workflow.AUDIENCE)
                opener.assert_not_called()

    def test_token_endpoint_rejects_unrelated_host(self):
        with patch.object(workflow, "build_opener") as opener, self.assertRaises(Unavailable):
            workflow._request_token(
                ENV | {"ACTIONS_ID_TOKEN_REQUEST_URL": "https://different.invalid/oidctoken"}, workflow.AUDIENCE,
            )
        opener.assert_not_called()

    def test_private_candidate_has_no_selector_and_retired_has_no_bytes(self):
        files = {}

        class Folder:
            def __truediv__(self, name):
                return SimpleNamespace(name=name, read_bytes=lambda: files[name])

        class Capture(BytesIO):
            def __init__(self, name):
                super().__init__()
                self.name = name

            def __exit__(self, *args):
                files[self.name] = self.getvalue()
                return super().__exit__(*args)

        def open_capture(path, mode, *, opener):
            self.assertEqual("xb", mode)
            self.assertIs(workflow._open_private, opener)
            self.assertNotIn(path.name, files)
            return Capture(path.name)

        with patch.object(workflow, "open", create=True, side_effect=open_capture):
            workflow._write_private_candidate(Folder(), RegularPreflight("current", b"stored png", b"stored profile"))
            self.assertEqual({"candidate.json", "cursor.png", "cursor.pointify"}, set(files))
            self.assertEqual(b"stored png", files["cursor.png"])
            self.assertEqual(b"stored profile", files["cursor.pointify"])
            self.assertNotIn(STABLE, files["candidate.json"].decode())
            files.clear()
            printed = StringIO()
            with (patch.object(workflow, "prepare_from_workflow", return_value=RegularPreflight("invalidate")),
                  patch.object(workflow, "Path", return_value=Folder()),
                  patch.object(workflow.tempfile, "TemporaryDirectory", return_value=nullcontext("folder")) as private_dir,
                  redirect_stdout(printed)):
                workflow.main({"RUNNER_TEMP": "isolated"})
            private_dir.assert_called_once_with(prefix="pointify-regular-review-", dir="isolated")
            self.assertEqual({"candidate.json"}, set(files))
            self.assertEqual("invalidate", json.loads(files["candidate.json"])["action"])
            self.assertNotIn(STABLE, printed.getvalue())
        with patch.object(workflow.os, "open", return_value=17) as open_system:
            self.assertEqual(17, workflow._open_private("file", 4))
        open_system.assert_called_once_with("file", 4, 0o600)
