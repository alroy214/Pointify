"""Synthetic tests of stock Gunicorn composition; no real credentials or network."""
from io import BytesIO
import os
from unittest import TestCase
from unittest.mock import Mock, patch

import render_wsgi as runtime

SERVICE = runtime._PREVIEW_RENDER | {
    "POINTIFY_V2_PUBLICATION_API": "1",
    "GOOGLE_CLOUD_PROJECT": "pointify-community-preview",
}
V1_SECRET = "fixture_only_never_sent"
OLD_SECRET = "old_fixture_never_used"


class ConfiguredRenderGalleryTest(TestCase):
    def request(self, app, path, method="POST"):
        received = []
        body = b"{}" if method == "POST" else b""
        list(app({"PATH_INFO": path, "REQUEST_METHOD": method, "CONTENT_TYPE": "application/json",
                  "CONTENT_LENGTH": str(len(body)), "wsgi.input": BytesIO(body)},
                 lambda status, _: received.append(status)))
        return received[0]

    def test_exact_service_stock_catalog_guard_and_existing_health(self):
        def worker(_, start):
            start("200 OK", [])
            return [b"ok"]
        config = SERVICE | {runtime._CATALOG_RUNTIME: "1"}
        for env, expected in (
            (SERVICE, "404 Not Found"),
            (config | {"RENDER_SERVICE_ID": "srv-other"}, "404 Not Found"),
            (config | {"FIRESTORE_EMULATOR_HOST": "localhost:8080"}, "404 Not Found"),
            (config, "403 Forbidden"),
        ):
            with self.subTest(expected=expected), patch.dict(os.environ, env, clear=True), \
                    patch("render_wsgi.staged_worker", return_value=worker), \
                    patch("preview_mount.adc_supplier") as adc:
                app = runtime.create_app()
                self.assertEqual(self.request(app, "/healthz", "GET"), "200 OK")
                self.assertEqual(self.request(app, runtime.CATALOG_TOP_THREE), expected)
                adc.assert_not_called()  # Even configured, unauthenticated requests cannot read data.

    def test_separate_sender_opt_in_ignores_legacy_only(self):
        def worker(_, start):
            start("200 OK", [])
            return [b"ok"]
        variants = (
            ({"POINTIFY_GALLERY_ACTIONS_TOKEN": OLD_SECRET, runtime._SENDER_RUNTIME: "1"}, False),
            ({runtime._SENDER_SECRET: V1_SECRET, runtime._CATALOG_RUNTIME: "1"}, False),
            ({runtime._SENDER_SECRET: "", runtime._SENDER_RUNTIME: "1"}, False),
            ({runtime._SENDER_SECRET: V1_SECRET, runtime._SENDER_RUNTIME: "1", "RENDER_SERVICE_ID": "srv-other"}, False),
            ({runtime._SENDER_SECRET: V1_SECRET, runtime._SENDER_RUNTIME: "1"}, True),
        )
        for config, expected in variants:
            with self.subTest(enabled=expected), patch.dict(os.environ, SERVICE | config, clear=True), \
                    patch("render_wsgi.staged_worker", return_value=worker), patch("preview_mount.adc_supplier"), \
                    patch("preview_mount.make_client_wsgi", return_value=worker) as mount:
                app = runtime.create_app()
                mount.assert_not_called()  # Startup does not initiate sender/network use.
                self.request(app, "/api/expert/v2/regular/slots/1/finalize")
                self.assertEqual(mount.call_count, 1)
                supplier = mount.call_args.kwargs.get("regular_gallery_credential")
                self.assertEqual(supplier is not None, expected)
                if supplier:
                    self.assertEqual(supplier(), V1_SECRET)

    def test_exact_gallery_app_is_mounted_on_both_committed_paths(self):
        from gallery_event_app_sender import FLAG

        def worker(_, start):
            start("200 OK", [])
            return [b"ok"]

        for config, expected in (
            ({}, False),
            ({FLAG: "1", "RENDER_SERVICE_ID": "srv-other"}, False),
            ({FLAG: "1"}, True),
        ):
            with self.subTest(enabled=expected), patch.dict(os.environ, SERVICE | config, clear=True), \
                    patch("render_wsgi.staged_worker", return_value=worker), patch("preview_mount.adc_supplier"), \
                    patch("preview_mount.make_client_wsgi", return_value=worker) as mount, \
                    patch("gallery_event_app_sender.make_gallery_event_sender") as sender:
                app = runtime.create_app()
                self.assertEqual(self.request(app, "/healthz", "GET"), "200 OK")
                sender.assert_not_called()
                self.assertEqual(self.request(app, "/api/expert/v2/jobs/" + "1" * 64, "GET"), "200 OK")
                for kind in ("regular", "expert"):
                    callback = mount.call_args.kwargs.get(kind + "_gallery_event_sender")
                    self.assertIs(callback, sender.return_value if expected else None)
                self.assertEqual(sender.call_count, int(expected))
                sender.return_value.assert_not_called()

    def test_creator_regular_inventory_gate_and_no_adc(self):
        def worker(_, start):
            start("200 OK", [])
            return [b"ok"]
        configured = SERVICE | {runtime._LIBRARY_RUNTIME: "1", runtime._CREATOR_GUEST_RUNTIME: "1",
                               runtime._CREATOR_REGULAR_INVENTORY_RUNTIME: "1",
                               runtime._CREATOR_INVENTORY_ALIAS: "a"*32}
        for env, expected in (
            (SERVICE, "404 Not Found"),
            (configured | {runtime._CREATOR_REGULAR_INVENTORY_RUNTIME: "0"}, "404 Not Found"),
            (configured | {runtime._CREATOR_INVENTORY_ALIAS: "invalid"}, "404 Not Found"),
            (configured | {"RENDER_SERVICE_ID": "srv-other"}, "404 Not Found"),
            (configured, "403 Forbidden"),
        ):
            with self.subTest(expected=expected), patch.dict(os.environ, env, clear=True), \
                    patch("render_wsgi.staged_worker", return_value=worker), \
                    patch("preview_mount.adc_supplier") as adc:
                app = runtime.create_app()
                self.assertEqual(self.request(app, "/healthz", "GET"), "200 OK")
                self.assertEqual(self.request(app, runtime.CREATOR_REGULAR_INVENTORY), expected)
                adc.assert_not_called()

    def test_current_regular_event_receiver_default_off_exact_gate_no_adc(self):
        def worker(_, start):
            start("200 OK", [])
            return [b"ok"]
        configured = SERVICE | {runtime._LIBRARY_RUNTIME: "1",
                               "POINTIFY_RENDER_GALLERY_EVENT_LIBRARY_OIDC_V1": "1",
                               runtime._CURRENT_REGULAR_EVENT_RUNTIME: "1",
                               runtime._EVENT_APP_SENDER_RUNTIME: "1"}
        for env, expected in (
            (SERVICE, "404 Not Found"),
            (configured | {runtime._CURRENT_REGULAR_EVENT_RUNTIME: "0"}, "404 Not Found"),
            (configured | {runtime._LIBRARY_RUNTIME: "0"}, "404 Not Found"),
            (configured | {"POINTIFY_RENDER_GALLERY_EVENT_LIBRARY_OIDC_V1": "0"}, "404 Not Found"),
            (configured | {runtime._EVENT_APP_SENDER_RUNTIME: "0"}, "404 Not Found"),
            (configured | {"RENDER_SERVICE_ID": "srv-other"}, "404 Not Found"),
            (configured | {"FIRESTORE_EMULATOR_HOST": "localhost:8080"}, "404 Not Found"),
            (configured, "403 Forbidden"),
        ):
            with (self.subTest(expected=expected), patch.dict(os.environ, env, clear=True),
                  patch("render_wsgi.staged_worker", return_value=worker),
                  patch("preview_mount.adc_supplier") as adc,
                  patch("regular_event_runtime.prepare_from_committed") as sender):
                app = runtime.create_app()
                self.assertEqual(self.request(app, "/healthz", "GET"), "200 OK")
                self.assertEqual(self.request(app, runtime.CURRENT_REGULAR_EVENT), expected)
                adc.assert_not_called()
                sender.assert_not_called()

    def test_current_regular_event_uses_existing_library_admission_semaphore(self):
        def worker(_, start):
            start("200 OK", [])
            return [b"ok"]
        def slow_library(_, start):
            start("200 OK", [])
            yield b"held"
        receiver = Mock(side_effect=worker)
        app = runtime.create_render_wsgi(worker, library_snapshot=slow_library, current_regular_event=receiver)
        held = app({"PATH_INFO":runtime.LIBRARY_PATHS[0], "REQUEST_METHOD":"GET"}, lambda *_:None)
        try:
            self.assertEqual(next(held), b"held")
            self.assertEqual(self.request(app, runtime.CURRENT_REGULAR_EVENT), "503 Service Unavailable")
            receiver.assert_not_called()
        finally:
            held.close()
        self.assertEqual(self.request(app, runtime.CURRENT_REGULAR_EVENT), "200 OK")
        receiver.assert_called_once()

