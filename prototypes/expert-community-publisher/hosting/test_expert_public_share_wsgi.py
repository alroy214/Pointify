"""Offline one-row parity and unmounted share route regression."""
import json
import unittest
from types import SimpleNamespace
from unittest.mock import Mock, patch
from urllib.request import Request

from expert_public_share_detail import render_exact_expert_detail
from expert_public_share_projection import LIBRARY_RELEASE, ORIGIN, ROUTE
import expert_public_share_wsgi as route
from firebase_gallery_catalog import Unavailable
from test_expert_public_share_github import AnonymousReader
from test_expert_public_share_projection import fixture


# Independent frozen Expert output of the actual existing Main append_cursor,
# a08f3eee35571e62808aa369c6329a6d9571cdca, unmoderated row only.
OLD_TITLES = {
    "cursor-bdc0921191fe6a5feadb94d191f0f3072dbd9026b06df6767dea1377bc3f4760": "Fire",
    "cursor-b4a7dbad0d66aeae641d28edf07fdfca6c3d1f7236a81053380816213b47b089": "Neon Alien",
    "cursor-0caa3942eee0232a1203e34585125269fb70a16f49ee68d2cad5f9fe2400916b": "Unicorn",
    "cursor-6865927be3fddb4d66e299dafaaf57e81a351b715f7238fe9cb5ee47beb0018c": "Ember",
    "cursor-981043f2d1c20330554a805335e5371fb00f7debe67fcf26a4ca9b0ceaa07e15": "Golden Arrow",
    "cursor-db92854851448cc1bad0fd02b078aecd0973de1ad55365b890732088fa92dcae": "Aqua Spark",
    "cursor-" + "a" * 64: "Expert",
}


def old_detail(stem, title):
    url = LIBRARY_RELEASE + stem
    return (f"# {title}\n\nType: Expert\n\nSample cursor\n\n"
            f'<a href="{url}.png"><img src="{url}.png" alt="{title} cursor" width="260"></a>\n\n'
            f"[**Download image**]({url}.png) · [**Download cursor profile**]({url}.pointify)\n\n"
            "[Back to the cursor library](../README.md)\n").encode("utf-8")


class ExpertDetailParityTest(unittest.TestCase):
    def test_exact_expert_writer_body(self):
        for stem, title in OLD_TITLES.items():
            for published in (None, "2026-01-01T00:00:00.000000000Z"):
                row = {"kind": "expert", "stem": stem, "caption": "Expert", "publishedAt": published}
                assets = {stem + ".png": "a" * 64, stem + ".pointify": "b" * 64}
                self.assertEqual(render_exact_expert_detail(row, assets), old_detail(stem, title))
                with self.assertRaises(Unavailable):
                    render_exact_expert_detail(dict(row, caption="untrusted"), assets)
                with self.assertRaises(Unavailable):
                    render_exact_expert_detail(row, {stem + ".png": "a" * 64})


class ExpertShareRouteTest(unittest.TestCase):
    def setUp(self):
        self.source, self.readback, self.row, _ = fixture()
        self.path = f"{ROUTE}/{self.source.publication_id}/{self.source.digest}"
        self.factory = Mock()
        self.guest = Mock()
        self.app = route.make_expert_public_share_wsgi(self.factory, self.guest, enabled=True)

    def reader(self):
        reader = AnonymousReader(self.source, self.readback, self.row)
        expected = {self.row["stem"] + ".png": self.source.digest,
                    self.row["stem"] + ".pointify": self.readback.ledger["assets"][1]["sha256"]}
        reader.detail = render_exact_expert_detail(self.row, expected).decode("utf-8")
        return reader

    def call(self, app=None, **overrides):
        env = {"REQUEST_METHOD": "GET", "PATH_INFO": self.path, "QUERY_STRING": "", "CONTENT_LENGTH": "0"}
        env.update(overrides)
        responses = []
        body = b"".join((app or self.app)(env, lambda status, headers: responses.append((status, dict(headers)))))
        self.assertEqual(len(responses), 1)
        status, headers = responses[0]
        self.assertEqual(headers["Cache-Control"], "no-store")
        self.assertEqual(headers["Content-Length"], str(len(body)))
        return status, headers, body

    def test_default_off_and_strict_request_shape(self):
        disabled = route.make_expert_public_share_wsgi(self.factory, self.guest)
        with patch.object(route, "read_current_expert_source") as source, \
                patch.object(route, "_new_anonymous_reader") as public:
            self.assertEqual(self.call(disabled)[0], "404 Not Found")
            for overrides in ({"PATH_INFO": self.path + "/bad"}, {"QUERY_STRING": "x=1"},
                              {"HTTP_AUTHORIZATION": "Bearer fake"}, {"CONTENT_LENGTH": "1"}):
                self.assertEqual(self.call(**overrides)[0], "404 Not Found")
            self.assertEqual(self.call(REQUEST_METHOD="POST")[0], "405 Method Not Allowed")
        source.assert_not_called()
        public.assert_not_called()
        self.factory.assert_not_called()
        self.guest.assert_not_called()

    def test_issue_recipient_and_revoked_source(self):
        with patch.object(route, "read_current_expert_source", return_value=self.source) as source, \
                patch.object(route, "_new_anonymous_reader", side_effect=lambda _: self.reader()) as public:
            status, headers, body = self.call()
            self.assertEqual(status, "200 OK")
            link = json.loads(body)["url"]
            self.assertTrue(link.startswith(ORIGIN + self.path + "/"))
            self.assertEqual(source.call_count, 2)
            self.assertEqual(public.call_count, 1)
            key = link.rsplit("/", 1)[1]
            status, headers, body = self.call(PATH_INFO=self.path + "/" + key)
            self.assertEqual(status, "303 See Other")
            self.assertEqual(headers["Location"], route.PUBLIC_DETAIL + self.row["stem"] + ".md")
            self.assertEqual(body, b"")
            self.assertEqual(source.call_count, 4)
            self.assertEqual(self.call(PATH_INFO=self.path + "/" + "f" * 64)[0], "404 Not Found")
            source.side_effect = [self.source, None]
            status, headers, _ = self.call(PATH_INFO=self.path + "/" + key)
            self.assertEqual(status, "404 Not Found")
            self.assertNotIn("Location", headers)

    def test_missing_public_ledger_or_moderated_page_not_inferred(self):
        for reason in ("ledger", "moderated"):
            reader = self.reader()
            if reason == "ledger":
                reader.ledger["assets"] = []
            else:
                reader.detail = reader.detail.replace("Sample cursor", "Unverified creator")
            with patch.object(route, "read_current_expert_source", return_value=self.source), \
                    patch.object(route, "_new_anonymous_reader", return_value=reader):
                self.assertEqual(self.call()[0], "404 Not Found")

    def test_anonymous_factory_never_reads_key_or_accepts_other_origin(self):
        original = Mock(return_value="sent")
        client = SimpleNamespace(open=original)
        with patch("gallery_event_review_receiver.PublicGithub", return_value=client) as construct:
            reader = route._new_anonymous_reader(route.monotonic() + 5)
        self.assertEqual(construct.call_args.kwargs["historical_env"], {})
        with self.assertRaises(Unavailable):
            construct.call_args.kwargs["load_key"]()
        request = Request(route.GITHUB_API + "git/ref/heads/main", method="GET")
        self.assertEqual(reader.open(request, timeout=4), "sent")
        original.assert_called_once()
        for request in (Request("https://example.invalid/other"),
                        Request(route.GITHUB_API + "git/ref/heads/main", method="POST"),
                        Request(route.GITHUB_API + "git/ref/heads/main", headers={"Authorization": "Bearer fake"})):
            with self.assertRaises(Unavailable):
                reader.open(request, timeout=4)
        original.assert_called_once()


if __name__ == "__main__":
    unittest.main()
