"""Offline synthetic WSGI edge probe fixtures; no network, keys, or backend."""
from concurrent.futures import ThreadPoolExecutor
from io import BytesIO
import os
from time import time
from threading import Barrier
import unittest
from unittest.mock import Mock, patch

import regular_review_edge_probe as probe
from regular_gallery_github_read import _reply
from render_wsgi import create_render_wsgi
import render_wsgi as runtime


class EdgeProbeTest(unittest.TestCase):
    def setUp(self):
        self.normal = Mock(side_effect=lambda request, start: _reply(start, "403 Forbidden", {"status": "forbidden"}))
        self.worker = Mock(side_effect=lambda request, start: _reply(start, "200 OK", {"status": "worker"}))
        self.wall, self.mono = [1_800_000_000], [100]
        self.env = probe._SCOPE | {probe.FLAG: "1", probe.COMMIT: "a" * 40,
            "RENDER_GIT_COMMIT": "a" * 40, probe.UNTIL: str(self.wall[0] + 60)}

    def configure(self, env=None, **kwargs):
        options = {"preview_enabled": True, "review_enabled": True,
                   "clock": lambda: self.wall[0], "elapsed": lambda: self.mono[0]}
        options.update(kwargs)
        return probe.configure_review_edge_probe(self.normal, self.env if env is None else env, **options)

    def request(self, **kwargs):
        result = {"PATH_INFO": probe.ROUTE, "REQUEST_METHOD": "POST", "QUERY_STRING": "",
            "HTTP_AUTHORIZATION": "Bearer " + probe.PUBLIC_TOKEN,
            "HTTP_ACCEPT": "application/json", "HTTP_CACHE_CONTROL": "no-store",
            "CONTENT_TYPE": "application/json", "CONTENT_LENGTH": str(len(probe.BODY)),
            "wsgi.input": BytesIO(probe.BODY)}
        result.update(kwargs)
        return result

    @staticmethod
    def invoke(app, request):
        start = Mock()
        body = list(app(request, start))
        start.assert_called_once()
        return start.call_args.args, body

    def test_default_off_and_scope_restrictions_keep_original_target(self):
        self.assertIs(probe.configure_review_edge_probe(self.normal, {}), self.normal)
        self.assertIs(self.configure(review_enabled=False), self.normal)
        self.assertIs(self.configure(preview_enabled=False), self.normal)
        for key, value in ((probe.FLAG, "0"), (probe.COMMIT, "b" * 40), ("RENDER_GIT_COMMIT", "x"),
            ("RENDER", "false"), ("RENDER_SERVICE_ID", "other"), ("RENDER_EXTERNAL_URL", "https://example.invalid"),
            (probe.UNTIL, "not-a-time"), (probe.UNTIL, str(self.wall[0])),
            (probe.UNTIL, str(self.wall[0]+probe.MAX_SECONDS+1))):
            with self.subTest(key=key):
                self.assertIs(self.configure(self.env | {key: value}), self.normal)
        self.normal.assert_not_called()
        self.worker.assert_not_called()

    def test_same_wsgi_path_and_response_helper_exact_21_bytes_once(self):
        target = self.configure()
        app = create_render_wsgi(self.worker, current_regular_review=target)
        request = self.request()
        response = self.invoke(app, request)
        expected = self.invoke(lambda _, start: _reply(start, "200 OK", {"status": "recorded"}), {})
        self.assertEqual(response, expected)
        (status, headers), body = response
        self.assertEqual(status, "200 OK")
        self.assertEqual(body, [b'{"status":"recorded"}'])
        self.assertEqual([v for k,v in headers if k.lower() == "content-length"], ["21"])
        self.assertFalse(any(k.lower() in ("content-encoding", "transfer-encoding") for k,_ in headers))
        second = self.request()
        self.assertEqual(self.invoke(app, second)[0][0], "404 Not Found")
        self.assertEqual(second["wsgi.input"].tell(), 0)
        self.normal.assert_not_called()
        self.worker.assert_not_called()

    def test_real_requests_unchanged_and_no_probe_authority(self):
        target = self.configure()
        app = create_render_wsgi(self.worker, current_regular_review=target)
        request = self.request(HTTP_AUTHORIZATION="Bearer unrelated-synthetic-normal")
        self.assertEqual(self.invoke(app, request)[0][0], "403 Forbidden")
        self.assertIs(self.normal.call_args.args[0], request)
        self.assertEqual(request["wsgi.input"].tell(), 0)
        self.assertEqual(self.invoke(app, self.request())[0][0], "200 OK")
        self.assertEqual(self.normal.call_count, 1)
        self.worker.assert_not_called()

    def test_malformed_synthetic_headers_never_read_or_forward(self):
        target = self.configure()
        for key, value in (("REQUEST_METHOD", "GET"), ("QUERY_STRING", "x=1"), ("CONTENT_TYPE", "text/plain"),
            ("HTTP_ACCEPT", "*/*"), ("HTTP_CACHE_CONTROL", ""), ("CONTENT_LENGTH", "1"),
            ("HTTP_TRANSFER_ENCODING", "chunked"), ("HTTP_CONTENT_ENCODING", "gzip")):
            request = self.request(**{key: value})
            with self.subTest(key=key):
                self.assertEqual(self.invoke(target, request)[0][0], "400 Bad Request")
                self.assertEqual(request["wsgi.input"].tell(), 0)
        self.assertEqual(self.invoke(target, self.request())[0][0], "200 OK")
        self.normal.assert_not_called()

    def test_exact_shape_wrong_body_is_consumed_and_never_forwarded(self):
        target = self.configure()
        request = self.request(**{"wsgi.input": BytesIO(b"0" * len(probe.BODY))})
        self.assertEqual(self.invoke(target, request)[0][0], "400 Bad Request")
        self.assertEqual(self.invoke(target, self.request())[0][0], "404 Not Found")
        self.normal.assert_not_called()

    def test_expiry_and_monotonic_deadline_prevent_probe_even_after_clock_change(self):
        target = self.configure()
        self.wall[0] += 60
        request = self.request()
        self.assertEqual(self.invoke(target, request)[0][0], "404 Not Found")
        self.assertEqual(request["wsgi.input"].tell(), 0)
        self.wall[0] -= 60
        self.mono[0] += 60
        self.assertEqual(self.invoke(target, self.request())[0][0], "404 Not Found")
        self.normal.assert_not_called()

    def test_concurrent_synthetic_attempts_only_one_process_grant(self):
        target = self.configure()
        ready = Barrier(2)
        def invoke():
            request = self.request()
            ready.wait(timeout=2)
            return self.invoke(target, request)[0][0]
        with ThreadPoolExecutor(max_workers=2) as pool:
            one, two = pool.submit(invoke), pool.submit(invoke)
            self.assertCountEqual([one.result(timeout=3), two.result(timeout=3)], ["200 OK", "404 Not Found"])
        self.normal.assert_not_called()
        self.worker.assert_not_called()

    def test_stock_create_app_mount_exact_scope_no_live_receiver_or_adc(self):
        config = self.env | {"POINTIFY_V2_PUBLICATION_API": "1", "GOOGLE_CLOUD_PROJECT": "pointify-community-preview",
            "POINTIFY_RENDER_GALLERY_LIBRARY_OIDC_V1": "1", "POINTIFY_RENDER_GALLERY_EVENT_LIBRARY_OIDC_V1": "1",
            "POINTIFY_RENDER_GALLERY_REGULAR_EVENT_V2": "1", "POINTIFY_RENDER_GALLERY_EVENT_APP_SENDER_V1": "1",
            "POINTIFY_RENDER_GALLERY_CURRENT_REGULAR_REVIEW_V1": "1",
            "POINTIFY_RENDER_GALLERY_REGULAR_EVENT_V2_TYPED_SENDER": "1",
            probe.UNTIL: str(int(time()) + 60)}
        variants = [(config, True), (config | {probe.FLAG: "0"}, False),
            (config | {probe.COMMIT: "b" * 40}, False), (config | {probe.UNTIL: str(int(time()) - 1)}, False),
            (config | {"RENDER_SERVICE_ID": "other"}, False),
            (config | {"GOOGLE_CLOUD_PROJECT": "other"}, False),
            (config | {"FIRESTORE_EMULATOR_HOST": "local"}, False),
            (config | {"POINTIFY_RENDER_GALLERY_CURRENT_REGULAR_REVIEW_V1": "0"}, False)]
        for env, active in variants:
            with (self.subTest(active=active, change=[k for k,v in env.items() if config.get(k) != v]),
                  patch.dict(os.environ, env, clear=True), patch("render_wsgi.staged_worker", return_value=self.worker),
                  patch("preview_mount.adc_supplier") as adc,
                  patch("regular_gallery_github_read._FixedGithubKeys") as keys,
                  patch("gallery_event_review_receiver.make_current_review_receiver", return_value=self.normal) as receiver):
                app = runtime.create_app()
                receiver.assert_not_called(); keys.assert_not_called(); adc.assert_not_called()
                response = self.invoke(app, self.request())
                self.assertEqual(response[0][0] == "200 OK", active)
                if active:
                    self.assertEqual(response[1], [b'{"status":"recorded"}'])
                    self.assertEqual(self.invoke(app, self.request())[0][0], "404 Not Found")
                    receiver.assert_not_called(); keys.assert_not_called()
                adc.assert_not_called()


if __name__ == "__main__":
    unittest.main()
