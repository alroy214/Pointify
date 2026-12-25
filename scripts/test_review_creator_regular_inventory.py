"""Synthetic proof transport and explicit scope; no network, account, or write."""
from copy import deepcopy
import json
import unittest
from unittest.mock import MagicMock, Mock, patch

import review_creator_regular_inventory as client
from test_review_missing_public_pairs import fixture, candidate, proof
from review_missing_public_pairs import reconcile, ReconciliationUnavailable

ALIAS = "a" * 32
REV = "f" * 64
NATIVE, LEGACY = "native-regular", "legacy-regular"


def discovery():
    return {"schema":1,"kind":"creator-regular-candidate-scope","creatorAlias":ALIAS,
            "completeWithinRegular":True,"revision":REV,"unresolvedCount":1,
            "rows":[candidate("c", LEGACY), candidate("a", NATIVE), candidate("b", NATIVE)]}


def encoded(value):
    return json.dumps(value).encode("ascii")


def response(data):
    if not data["targets"]:
        return encoded(discovery())
    return encoded({"schema":1,"kind":"creator-regular-exact-proof-scope","creatorAlias":ALIAS,
                    "revision":REV,"rows":[proof(t["publicId"][0],t["type"]) for t in data["targets"]]})


class CreatorRegularClientTest(unittest.TestCase):
    def test_exact_scoped_inventory_classifies_unlinked_missing_and_existing(self):
        _, _, inv = fixture()
        fetch = Mock(side_effect=response)
        report = client.review(ALIAS, fetch, lambda: deepcopy(inv))
        self.assertEqual(report["coverage"], "reviewed-creator-regular-only")
        self.assertEqual(report["kind"], "read-only-creator-regular-reconciliation")
        self.assertFalse(report["authorizesWrites"])
        self.assertEqual(report["unidentifiedCount"], 1)
        self.assertEqual({r["publicId"][0]:r["classification"] for r in report["rows"]},
                         {"a":"already-linked-current","b":"missing-both","c":"exact-unlinked"})
        self.assertEqual(fetch.call_count, 4)
        self.assertEqual([x.args[0]["expectedRevision"] for x in fetch.call_args_list], [None,REV,REV,None])
        with self.assertRaises(ReconciliationUnavailable):
            reconcile(discovery(), [], discovery(), inv, inv)

    def test_explicit_503_is_unresolved_no_retry_and_other_batch_still_exact(self):
        _, _, inv = fixture()
        def fetch(data):
            if data["targets"] and data["targets"][0]["type"] == LEGACY:
                raise client.ScopeUnavailable()
            return response(data)
        f = Mock(side_effect=fetch)
        report = client.review(ALIAS, f, lambda: deepcopy(inv))
        self.assertEqual(f.call_count, 4)
        self.assertEqual(next(r["classification"] for r in report["rows"] if r["type"] == LEGACY), "unresolved")
        self.assertFalse(report["authorizesWrites"])

    def test_malformed_expert_or_private_fields_and_wrong_alias_fail(self):
        for mutation in (lambda d:d["rows"][0].update(type="expert"),
                         lambda d:d["rows"][0].update(sourceId="private"),
                         lambda d:d.update(creatorAlias="0"*32),
                         lambda d:d.update(completeWithinRegular=False)):
            bad = discovery(); mutation(bad)
            with self.assertRaises(client.Unavailable):
                client._decode(encoded(bad), ALIAS)
        request = client._request(ALIAS, REV, ((NATIVE,"a"*32),))
        bad = json.loads(response(request)); bad["rows"][0]["pngBase64"] = "private"
        with self.assertRaises(client.Unavailable):
            client._decode(encoded(bad), ALIAS, REV, ((NATIVE,"a"*32),))

    def test_changed_discovery_or_inventory_fails_entire_report(self):
        _, _, inv = fixture()
        changed = deepcopy(inv); changed["releaseId"] += 1
        with self.assertRaises(client.Unavailable):
            client.review(ALIAS, response, Mock(side_effect=[deepcopy(inv),changed]))
        count = 0
        def changed_discovery(data):
            nonlocal count
            if not data["targets"]:
                count += 1
                d = discovery()
                if count == 2: d["revision"] = "0"*64
                return encoded(d)
            return response(data)
        with self.assertRaises(client.Unavailable):
            client.review(ALIAS, changed_discovery, lambda: deepcopy(inv))

    def test_wrong_workflow_or_conflicting_mode_never_mints_token(self):
        env = {"POINTIFY_LIBRARY_REVIEW_BOOTSTRAP":"true", "POINTIFY_LIBRARY_PREPARE_BOOTSTRAP":"false"}
        with patch.object(client,"_mint_job_token") as mint:
            with self.assertRaises(client.Unavailable):
                client.run_from_workflow(env)
            env["POINTIFY_LIBRARY_REVIEW_BOOTSTRAP"] = "false"
            with self.assertRaises(client.Unavailable):
                client.run_from_workflow(env)
            mint.assert_not_called()


    def test_fixed_preflight_phase_never_reports_underlying_data(self):
        env = {"POINTIFY_LIBRARY_REVIEW_BOOTSTRAP": "false",
               "POINTIFY_LIBRARY_PREPARE_BOOTSTRAP": "false",
               "POINTIFY_LIBRARY_CREATOR_ALIAS": ALIAS,
               "POINTIFY_LIBRARY_GITHUB_READ_TOKEN": "fixture_" + "a"*32}
        with (patch.object(client, "_reviewed_bootstrap_revision", return_value="a" * 40),
              patch.object(client, "_mint_job_token", side_effect=client.Unavailable("private sentinel")),
              patch.object(client, "_post") as post):
            with self.assertRaises(SystemExit) as error:
                client.main(env)
            self.assertIn("oidc-request", str(error.exception))
            self.assertNotIn("private sentinel", str(error.exception))
            post.assert_not_called()
        def github_error(expected_main, note, get_json):
            note("github-context-main")
            raise client.Unavailable("private sentinel")
        with (patch.object(client, "_reviewed_bootstrap_revision", return_value="a" * 40),
              patch.object(client, "_mint_job_token", return_value="token"),
              patch.object(client, "_read_inventory", side_effect=github_error),
              patch.object(client, "_post") as post):
            with self.assertRaises(SystemExit) as error:
                client.main(env)
            self.assertIn("github-context-main", str(error.exception))
            self.assertNotIn("private sentinel", str(error.exception))
            post.assert_not_called()

    def test_unrecognized_phase_is_not_echoed(self):
        self.assertEqual(client.ReviewPhaseUnavailable("private sentinel").phase, "review-unavailable")


    def test_scoped_github_main_get_uses_existing_read_token_and_no_redirect(self):
        token = "fixture_" + "a" * 32
        sha = "b" * 40
        path = "/git/ref/heads/main"
        url = client.GITHUB_API + path
        get = client._scoped_github_reader(token, sha, deadline=client.monotonic()+30)
        reply = MagicMock()
        reply.status = 200
        reply.geturl.return_value = url
        reply.headers.get_content_type.return_value = "application/json"
        reply.headers.get_all.return_value = None
        reply.read.return_value = encoded({"object":{"sha":sha}})
        with patch.object(client, "build_opener") as opener:
            opener.return_value.open.return_value.__enter__.return_value = reply
            self.assertEqual(get(path), {"object":{"sha":sha}})
            req = opener.return_value.open.call_args.args[0]
            self.assertEqual(req.full_url, url)
            self.assertEqual(req.get_method(), "GET")
            self.assertEqual(req.get_header("Authorization"), "Bearer " + token)
            self.assertEqual(req.get_header("Cache-control"), "no-cache, no-store")
            self.assertIsInstance(opener.call_args.args[1], client._NoRedirect)
            for rejected in ("https://other.invalid/", "/issues", "/releases/1/assets?per_page=100&page=1",
                             "/contents/README.md?ref="+sha, path+"?ref="+sha):
                with self.assertRaises(client.ScopedGithubUnavailable):
                    get(rejected)
            self.assertEqual(opener.return_value.open.call_count, 1)

    def test_job_bearer_accepts_legacy_and_stateless_formats_without_logging(self):
        sha = "b" * 40
        path = "/git/ref/heads/main"
        url = client.GITHUB_API + path
        # Synthetic, deliberately unsigned examples: no real credentials.
        tokens = ("fixture_" + "a" * 32,
                  "fixture_123_" + "a" * 48 + "." + "b" * 400 + "." + "c" * 128)
        for token in tokens:
            reply = MagicMock()
            reply.status = 200
            reply.geturl.return_value = url
            reply.headers.get_content_type.return_value = "application/json"
            reply.headers.get_all.return_value = None
            reply.read.return_value = encoded({"object":{"sha":sha}})
            with patch.object(client, "build_opener") as opener:
                opener.return_value.open.return_value.__enter__.return_value = reply
                get = client._scoped_github_reader(token, sha, deadline=client.monotonic()+30)
                self.assertEqual(get(path), {"object":{"sha":sha}})
                req = opener.return_value.open.call_args.args[0]
                self.assertEqual(req.full_url, url)
                self.assertEqual(req.get_method(), "GET")
                self.assertEqual(req.get_header("Authorization"), "Bearer " + token)
                self.assertIsInstance(opener.call_args.args[1], client._NoRedirect)
                with self.assertRaises(client.ScopedGithubUnavailable):
                    get("https://other.invalid/")
                self.assertEqual(opener.return_value.open.call_count, 1)

    def test_invalid_bearer_is_rejected_before_transport_with_fixed_reason(self):
        valid = "a" * 40
        for token in (None, "", "short", valid + " ", valid + "\r\nX-Evil: value",
                      valid + "\t", valid + "\x00", valid + "\x7f", valid + "é",
                      valid + ":unexpected", "a" * (client.GITHUB_TOKEN_MAX + 1),
                      valid + "=a"):
            with patch.object(client, "build_opener") as opener:
                with self.assertRaises(client.ScopedGithubUnavailable) as error:
                    client._scoped_github_reader(token, "b" * 40, deadline=client.monotonic()+30)
                self.assertEqual(error.exception.reason, "github-read-token")
                self.assertEqual(str(error.exception), "github-read-token")
                opener.assert_not_called()

    def test_github_http_and_transport_diagnostics_never_echo_response(self):
        get = client._scoped_github_reader("fixture_"+"a"*32, "b"*40, deadline=client.monotonic()+30)
        path = "/git/ref/heads/main"
        url = client.GITHUB_API + path
        for problem, label in ((client.HTTPError(url,403,"private sentinel",{},None),"github-http-forbidden"),
                               (client.HTTPError(url,429,"private sentinel",{},None),"github-http-throttled"),
                               (client.HTTPError(url,302,"private sentinel",{},None),"github-redirect"),
                               (client.URLError("private sentinel"),"github-transport")):
            with patch.object(client, "build_opener") as opener:
                opener.return_value.open.side_effect = problem
                with self.assertRaises(client.ScopedGithubUnavailable) as error:
                    get(path)
                self.assertEqual(error.exception.reason, label)
                self.assertNotIn("private sentinel", str(error.exception))

    def test_exact_current_main_mismatch_or_shape_stops_before_other_reads(self):
        for value, label in (({"object":{"sha":"c"*40}}, "github-main-mismatch"),
                             ({"object":{"sha":"private sentinel"}}, "github-main-response-shape")):
            get = Mock(return_value=value)
            note = Mock()
            with self.assertRaises(client.Unavailable):
                client.read_live_public_context(expected_main="b"*40, note=note, get_json=get)
            get.assert_called_once_with("/git/ref/heads/main")
            self.assertEqual(note.call_args.args, (label,))


if __name__ == "__main__":
    unittest.main()
