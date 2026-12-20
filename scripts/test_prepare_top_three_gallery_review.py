"""Synthetic fixtures only: no real credentials, calls or publication."""
from base64 import b64encode
from copy import deepcopy
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock, patch

import prepare_top_three_gallery_review as client
from publish_github_gallery import validate_bundle
from test_publish_github_gallery import GitHub, OLD
from stage_firebase_gallery import BEGIN, END

README = ("prefix\n### Featured cursors\n| **Neon Edge** | **Amethyst** | **Phantom** |\n"
          + BEGIN + "\nlegacy block\n" + END + "\nsuffix\n")
PNG = b"\x89PNG\r\n\x1a\nfixture"
PROFILE = b'{"fixture":true}'
PROOF = "3" * 64
WIRE = {"schema": 1, "proof": PROOF, "items": [{
    "kind": "vector", "caption": "Vector", "stem": "cursor-" + "a" * 64,
    "publishedAt": "2026-12-20T08:02:03.123456789Z",
    "pngSha256": sha256(PNG).hexdigest(), "profileSha256": sha256(PROFILE).hexdigest(),
    "pngBase64": b64encode(PNG).decode(), "profileBase64": b64encode(PROFILE).decode(),
}]}
ENV = {
    "GITHUB_REPOSITORY": client.REPO, "GITHUB_REPOSITORY_ID": client.REPO_ID, "GITHUB_REF": client.REF,
    "GITHUB_WORKFLOW_REF": client.WORKFLOW_REF, "GITHUB_EVENT_NAME": "workflow_dispatch",
    "RUNNER_ENVIRONMENT": "github-hosted",
}


class CatalogReviewTest(TestCase):
    def run_review(self, responses, callback):
        with TemporaryDirectory() as temp, patch.object(client, "_fetch", side_effect=responses) as fetch:
            try:
                client.stage_current_catalog(README, ENV | {"RUNNER_TEMP": temp}, callback)
            finally:
                self.assertEqual(list(Path(temp).iterdir()), [])
        self.assertEqual(fetch.call_count, 2)

    def test_exact_bytes_current_bundle_and_legacy_readme(self):
        def inspect(folder, proof):
            block, assets = validate_bundle(folder)
            stem = WIRE["items"][0]["stem"]
            self.assertEqual(assets, {stem + ".png": PNG, stem + ".pointify": PROFILE})
            self.assertIn(client.ASSETS + stem + ".png", block)
            self.assertEqual(proof, PROOF)
            result = (folder / "README.md").read_text()
            self.assertEqual(result.split(BEGIN)[0], README.split(BEGIN)[0])
            self.assertEqual(result.split(END)[1], README.split(END)[1])
        callback = Mock(side_effect=inspect)
        self.run_review([WIRE, deepcopy(WIRE)], callback)
        callback.assert_called_once()

    def test_three_mixed_preserve_authoritative_rank(self):
        rows = [WIRE["items"][0], dict(WIRE["items"][0], kind="expert", caption="Expert",
                                      stem="cursor-" + "b" * 64, publishedAt="2026-12-19T08:02:03.123456789Z"),
                dict(WIRE["items"][0], stem="cursor-" + "c" * 64,
                     publishedAt="2026-12-18T08:02:03.123456789Z")]
        full = dict(WIRE, items=rows)
        def inspect(folder, _):
            block, assets = validate_bundle(folder)
            self.assertEqual(len(assets), 6)
            self.assertEqual([block.index(row["stem"]) for row in rows],
                             sorted(block.index(row["stem"]) for row in rows))
        self.run_review([full, full], inspect)
        with self.assertRaises(client.Unavailable):
            self.run_review([dict(full, items=list(reversed(rows)))], Mock())

    def test_explicit_complete_empty_is_not_unavailable(self):
        empty = dict(WIRE, items=[])
        callback = Mock(side_effect=lambda folder, _: self.assertEqual(validate_bundle(folder)[1], {}))
        self.run_review([empty, empty], callback)
        callback.assert_called_once()

    def test_partial_missing_or_stale_never_invokes_writer(self):
        malformed = deepcopy(WIRE)
        del malformed["items"][0]["profileBase64"]
        corrupt = deepcopy(WIRE)
        corrupt["items"][0]["profileSha256"] = "f" * 64
        callback = Mock()
        for replies in ([None], [malformed], [corrupt], [WIRE, client.Unavailable()],
                        [WIRE, dict(WIRE, proof="4" * 64)], [WIRE, dict(WIRE, items=[])]):
            with self.subTest(replies=replies), self.assertRaises(client.Unavailable):
                self.run_review(replies, callback)
        callback.assert_not_called()

    def test_exact_token_audience_and_http_scope(self):
        reply = Mock()
        reply.__enter__ = Mock(return_value=reply)
        reply.__exit__ = Mock(return_value=False)
        reply.status = 200
        reply.geturl.return_value = client.ENDPOINT
        reply.headers.get.return_value = None
        reply.headers.get_content_type.return_value = "application/json"
        reply.read1.side_effect = BytesIO(json.dumps(WIRE).encode()).read1
        with patch.object(client, "_mint_job_token", return_value="x.y.z") as mint, patch.object(client, "build_opener") as opener:
            opener.return_value.open.return_value = reply
            self.assertEqual(client._fetch(ENV), WIRE)
            mint.assert_called_once_with(ENV, client.AUDIENCE)
            req = opener.return_value.open.call_args.args[0]
            self.assertEqual(req.full_url, client.ENDPOINT)
            self.assertEqual(req.data, b"{}")
            self.assertEqual(req.method, "POST")
        with patch.object(client, "_mint_job_token") as mint:
            with self.assertRaises(client.Unavailable):
                client._fetch(ENV | {"GITHUB_REF": "refs/heads/other"})
            mint.assert_not_called()

    def spread_for_publication(self, replies, gh):
        with TemporaryDirectory() as temp, patch.object(client, "_fetch", side_effect=replies):
            try:
                client.publish_current_catalog(README, ENV | {"RUNNER_TEMP": temp}, gh)
            finally:
                self.assertEqual(list(Path(temp).iterdir()), [])

    def test_publication_blocked_before_any_release_mutation(self):
        gh = GitHub()
        with self.assertRaises(client.Unavailable):
            self.spread_for_publication([WIRE, WIRE, dict(WIRE, items=[])], gh)
        self.assertEqual(gh.calls, [])
        self.assertIn(OLD + ".svg", gh.current)

    def test_stale_after_upload_does_not_stage_or_retire(self):
        gh = GitHub()
        with self.assertRaises(client.Unavailable):
            self.spread_for_publication([WIRE, WIRE, WIRE, dict(WIRE, proof="f" * 64)], gh)
        self.assertEqual([action for action, _ in gh.calls], ["upload", "upload"])
        self.assertIsNone(gh.candidate)
        self.assertIn(OLD + ".svg", gh.current)

    def test_current_candidate_stages_but_waits_for_readme_to_retire(self):
        gh = GitHub()
        self.spread_for_publication([WIRE] * 4, gh)
        self.assertEqual([action for action, _ in gh.calls], ["upload", "upload", "stage"])
        self.assertIn(OLD + ".svg", gh.current)
        self.assertIn("Latest from the Community", gh.candidate)

    def test_hide_during_retirement_checks_preserves_previous_assets(self):
        already_live = client._files(README, client._snapshot(WIRE)[1])["README.md"].decode()
        gh = GitHub()
        gh.readme_content = already_live
        with self.assertRaises(client.Unavailable):
            self.spread_for_publication([WIRE, WIRE, WIRE, WIRE, dict(WIRE, items=[])], gh)
        self.assertTrue(any(action == "stage" for action, _ in gh.calls))
        self.assertFalse(any(action == "delete" for action, _ in gh.calls))
        self.assertIn(OLD + ".svg", gh.current)

    def test_diagnostics_never_echo_endpoint_or_credential(self):
        sentinel = "credential_never_log_fixture"
        addr = "https://unsafe.invalid/path?opaque=" + sentinel
        for env, stage in (
            (ENV | {"GITHUB_REF": "private-ref-never-log"}, "job-scope"),
            (ENV, "oidc-endpoint-missing"),
            (ENV | {"ACTIONS_ID_TOKEN_REQUEST_URL": addr}, "oidc-endpoint-rejected"),
            (ENV | {"ACTIONS_ID_TOKEN_REQUEST_URL":
                    "https://fixture.actions.githubusercontent.com/foo/oidctoken?opaque=" + sentinel},
             "oidc-credential-missing"),
        ):
            with self.subTest(stage=stage), patch.object(client, "build_opener") as opener:
                with self.assertRaises(client.OidcReadUnavailable) as caught:
                    client._fetch(env)
                opener.assert_not_called()
            self.assertEqual(caught.exception.stage, stage)
            self.assertNotIn(sentinel, str(caught.exception))
            self.assertNotIn("private-ref-never-log", str(caught.exception))
            self.assertNotIn("unsafe.invalid", str(caught.exception))

    def test_stale_proof_has_fixed_non_data_stage(self):
        callback = Mock()
        with self.assertRaises(client.OidcReadUnavailable) as caught:
            self.run_review([WIRE, dict(WIRE, proof="4" * 64)], callback)
        self.assertEqual(caught.exception.stage, "snapshot-changed")
        callback.assert_not_called()
