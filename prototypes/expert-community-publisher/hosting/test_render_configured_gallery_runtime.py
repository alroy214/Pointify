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

    def test_typed_sender_gateway_mount_off_by_default_and_never_legacy_fallback(self):
        from regular_firestore_contract import CommittedRegularChoice, CommittedRegularDispatch
        from firestore_server import gallery_read_deadline
        from time import monotonic

        def worker(_, start):
            start("200 OK", [])
            return [b"ok"]
        base = SERVICE | {runtime._LIBRARY_RUNTIME:"1", "POINTIFY_RENDER_GALLERY_EVENT_LIBRARY_OIDC_V1":"1",
                          runtime._CURRENT_REGULAR_EVENT_RUNTIME:"1", runtime._EVENT_APP_SENDER_RUNTIME:"1"}
        for config, outcome in ((base, "legacy"),
                                (base | {runtime._TYPED_REGULAR_EVENT_SENDER_RUNTIME:"1"}, "typed"),
                                (base | {runtime._TYPED_REGULAR_EVENT_SENDER_RUNTIME:"1",
                                         "POINTIFY_RENDER_GALLERY_EVENT_LIBRARY_OIDC_V1":"0"}, "pending"),
                                (base | {runtime._TYPED_REGULAR_EVENT_SENDER_RUNTIME:"1",
                                         runtime._CURRENT_REGULAR_EVENT_RUNTIME:"0"}, "pending")):
            with (self.subTest(outcome=outcome), patch.dict(os.environ, config, clear=True),
                  patch("render_wsgi.staged_worker", return_value=worker), patch("preview_mount.adc_supplier"),
                  patch("preview_mount.make_client_wsgi", return_value=worker) as native,
                  patch("gallery_event_app_sender.configured_gallery_event_sender") as legacy,
                  patch("regular_event_runtime.make_gallery_event_sender") as exact,
                  patch("firestore_server.Firestore") as proof_db,
                  patch("regular_event_runtime.prepare_from_committed") as current):
                exact.return_value.return_value = True
                app = runtime.create_app()
                self.assertEqual(self.request(app, "/healthz", "GET"), "200 OK")
                legacy.assert_not_called(); proof_db.assert_not_called(); exact.assert_not_called()
                self.assertEqual(self.request(app, "/api/expert/v2/jobs/"+"1"*64, "GET"), "200 OK")
                kwargs = native.call_args.kwargs
                self.assertIs(kwargs["expert_gallery_event_sender"], legacy.return_value)
                regular = kwargs["regular_gallery_event_sender"]
                proof_db.assert_not_called(); current.assert_not_called()
                if outcome == "legacy":
                    self.assertIs(regular, legacy.return_value)
                    exact.assert_not_called()
                elif outcome == "pending":
                    self.assertFalse(regular({"kind":"regular", "stableId":"a"*64}))
                    exact.assert_not_called(); proof_db.assert_not_called()
                    self.assertNotIn("regular_gallery_credential", kwargs)
                else:
                    self.assertIs(type(regular), CommittedRegularDispatch)
                    self.assertFalse(regular({"kind":"regular", "stableId":"a"*64}))
                    proof_db.assert_not_called()
                    chosen = CommittedRegularChoice("a"*64, "2026-01-01T00:00:00Z", "current", 1,
                                                    "2026-01-01T00:00:00Z")
                    before = monotonic()
                    def prepare(proof, stable, *, enabled, expected_choice):
                        self.assertIs(proof, proof_db.return_value)
                        self.assertEqual((stable, enabled, expected_choice), (chosen.stable, True, chosen))
                        self.assertEqual(proof_db.call_args.kwargs["read_deadline"], gallery_read_deadline())
                        self.assertTrue(before < gallery_read_deadline() <= monotonic()+40)
                        return object()
                    current.side_effect = prepare
                    self.assertTrue(regular(chosen))
                    self.assertIsNone(gallery_read_deadline())
                    proof_db.assert_called_once(); exact.return_value.assert_called_once()
                    self.assertNotIn("catalog_snapshot", proof_db.call_args.kwargs)
                legacy.return_value.assert_not_called()

    def test_creator_regular_recovery_asset_default_off_exact_gate_no_adc(self):
        def worker(_, start):
            start("200 OK", [])
            return [b"ok"]
        configured = SERVICE | {runtime._LIBRARY_RUNTIME: "1", runtime._CREATOR_GUEST_RUNTIME: "1",
                               runtime._CREATOR_REGULAR_INVENTORY_RUNTIME: "1",
                               runtime._CREATOR_INVENTORY_ALIAS: "a"*32}

        recovery = configured | {runtime._CREATOR_INVENTORY_ALIAS: runtime._REVIEWED_RECOVERY_ALIAS,
                                 runtime._LIBRARY_WRITER_RUNTIME: "1",
                                 runtime._SELECTED_LIBRARY_RUNTIME: "1",
                                 runtime._CREATOR_REGULAR_RECOVERY_RUNTIME: "1"}
        for env, expected in (
            (SERVICE, "404 Not Found"),
            (recovery | {runtime._CREATOR_REGULAR_RECOVERY_RUNTIME: "0"}, "404 Not Found"),
            (recovery | {runtime._CREATOR_INVENTORY_ALIAS: "a"*32}, "404 Not Found"),
            (recovery | {runtime._CREATOR_REGULAR_INVENTORY_RUNTIME: "0"}, "404 Not Found"),
            (recovery | {runtime._CREATOR_GUEST_RUNTIME: "0"}, "404 Not Found"),
            (recovery | {runtime._LIBRARY_RUNTIME: "0"}, "404 Not Found"),
            (recovery | {runtime._LIBRARY_WRITER_RUNTIME: "0"}, "404 Not Found"),
            (recovery | {runtime._SELECTED_LIBRARY_RUNTIME: "0"}, "404 Not Found"),
            (recovery | {"GOOGLE_CLOUD_PROJECT": "other"}, "404 Not Found"),
            (recovery | {"RENDER_SERVICE_ID": "srv-other"}, "404 Not Found"),
            (recovery | {"RENDER_EXTERNAL_URL": "https://other.invalid"}, "404 Not Found"),
            (recovery | {"FIRESTORE_EMULATOR_HOST": "localhost:8080"}, "404 Not Found"),
            (recovery | {"FIREBASE_AUTH_EMULATOR_HOST": "localhost:9099"}, "404 Not Found"),
            (recovery, "403 Forbidden"),
        ):
            with self.subTest(recovery=expected, env=env), patch.dict(os.environ, env, clear=True), \
                    patch("render_wsgi.staged_worker", return_value=worker), \
                    patch("preview_mount.adc_supplier") as adc, patch("firestore_server.Firestore") as firestore:
                app = runtime.create_app()
                self.assertEqual(self.request(app, "/healthz", "GET"), "200 OK")
                self.assertEqual(self.request(app, runtime.CREATOR_REGULAR_RECOVERY_ASSET), expected)
                adc.assert_not_called()
                firestore.assert_not_called()

    def test_regular_creator_share_requires_its_own_exact_preview_gate(self):
        def worker(_, start):
            start("200 OK", [])
            return [b"ok"]

        alias, item, digest, date = "a"*32, "b"*32, "c"*64, "2026-12-20T00:00:01Z"
        regular = f"/api/expert/v2/creator/{alias}/regular/share-v1/{item}/{digest}/{date}"
        expert = f"/api/expert/v2/creator/source/expert/share-v1/{'d'*64}/{digest}"
        existing = SERVICE | {runtime._CREATOR_GUEST_RUNTIME: "1", runtime._EXPERT_CREATOR_SOURCE_ALIAS: "1"}
        flag = runtime._REGULAR_CREATOR_SHARE
        optin = existing | {flag: "1"}
        for env, allowed, existing_expert in (
            (existing, False, True),
            (existing | {flag: "true"}, False, True),
            (existing | {flag: "0"}, False, True),
            (optin, True, True),
            (optin | {runtime._EXPERT_CREATOR_SOURCE_ALIAS: "0"}, False, False),
            (optin | {runtime._CREATOR_GUEST_RUNTIME: "0"}, False, False),
            (optin | {"RENDER_SERVICE_ID": "srv-other"}, False, False),
            (optin | {"RENDER_EXTERNAL_URL": "https://other.invalid"}, False, False),
            (optin | {"GOOGLE_CLOUD_PROJECT": "other"}, False, False),
            (optin | {"FIRESTORE_EMULATOR_HOST": "localhost:8080"}, False, False),
            (optin | {"FIREBASE_AUTH_EMULATOR_HOST": "localhost:9099"}, False, False),
            (optin | {"POINTIFY_V2_PUBLICATION_API": "0"}, False, False),
            ({key: value for key, value in optin.items() if key != "RENDER"}, False, False),
        ):
            with (
                self.subTest(allowed=allowed, existing_expert=existing_expert),
                patch.dict(os.environ, env, clear=True),
                patch("render_wsgi.staged_worker", return_value=worker),
                patch("preview_mount.adc_supplier") as adc,
                patch("firestore_server.Firestore") as db,
                patch("creator_portfolio_guest.read_regular_creator_share", return_value=({"schema": 1}, [])) as read,
                patch("creator_portfolio_guest.read_expert_creator_source_alias", return_value=({"schema": 1}, [])) as expert_read,
            ):
                app = runtime.create_app()
                self.assertEqual(self.request(app, "/healthz", "GET"), "200 OK")
                self.assertEqual(self.request(app, regular, "GET"), "200 OK" if allowed else "404 Not Found")
                self.assertEqual(db.call_count, int(allowed))
                self.assertEqual(read.call_count, int(allowed))
                if allowed:
                    self.assertEqual(read.call_args.args, (db.return_value, alias, item, digest, date))
                self.assertEqual(self.request(app, regular, "POST"), "404 Not Found")
                self.assertEqual(db.call_count, int(allowed))
                self.assertEqual(read.call_count, int(allowed))
                self.assertEqual(self.request(app, expert, "GET"), "200 OK" if existing_expert else "404 Not Found")
                self.assertEqual(expert_read.call_count, int(existing_expert))
                self.assertEqual(db.call_count, int(allowed) + int(existing_expert))
                adc.assert_not_called()
