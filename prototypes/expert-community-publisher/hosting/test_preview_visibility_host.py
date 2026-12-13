from dataclasses import replace
from threading import Event
import io
import os
import unittest
from unittest.mock import Mock, patch

import preview_visibility_host as h
from render_wsgi import create_render_wsgi


class HostCompositionTest(unittest.TestCase):
    def setUp(self):
        self.deps = h.PreviewVisibilityDependencies(
            db=object(), approved_signing_digests=("a"*64,), approved_version_codes=(7,),
            firebase_admin_app=object(), trusted_https=Mock(), admit_proof=Mock(),
            prove_attribution=Mock(), prove_receipt_storage_ready=Mock(return_value=True),
            worker_pid=os.getpid(), single_worker=True, preload=False, enabled=True,
        )

    def test_off_and_wrong_context_do_not_load_provider_or_schedule(self):
        with patch.object(h, "google_keystore_provider") as provider, patch.object(h, "_right_transport", return_value=True), \
                patch.dict(os.environ, {"GOOGLE_CLOUD_PROJECT":h.PROJECT}):
            for cfg in (None, replace(self.deps, enabled=False), replace(self.deps, single_worker=False),
                        replace(self.deps, preload=True), replace(self.deps, worker_pid=-1),
                        replace(self.deps, prove_attribution=None)):
                self.assertIsNone(h.compose_preview_visibility(cfg))
            provider.assert_not_called()

    def test_enabled_passes_exact_real_dependency_slots_and_never_uses_cache_failure(self):
        with patch.object(h, "GoogleKeystoreStatusCache") as cache_type, patch.object(h, "_StatusRefresh") as schedule, \
                patch.object(h, "google_keystore_provider") as factory, \
                patch.object(h, "preview_revoked_firebase_verifier") as firebase, \
                patch.object(h, "PreviewNativeVisibilityFunction") as service, \
                patch.object(h, "PreviewVisibilityNativeIngress") as ingress, \
                patch.object(h, "_right_transport", return_value=True), patch.dict(os.environ, {"GOOGLE_CLOUD_PROJECT":h.PROJECT}):
            firebase.return_value = None
            self.assertIsNone(h.compose_preview_visibility(self.deps))
            factory.assert_not_called()
            firebase.return_value = Mock()
            cache = cache_type.return_value
            cache.return_value = None
            factory.return_value = None
            self.assertIsNone(h.compose_preview_visibility(self.deps))
            schedule.assert_not_called()
            factory.return_value = Mock()
            app = h.compose_preview_visibility(self.deps)
            self.assertIsNotNone(app)
            self.assertIs(factory.call_args.kwargs["authenticated_google_status"], cache)
            self.assertTrue(ingress.call_args.kwargs["enabled"])
            self.assertIs(ingress.call_args.kwargs["trusted_https"], self.deps.trusted_https)
            deps = service.call_args.kwargs
            self.assertTrue(deps["enabled"])
            self.assertFalse(deps["demo"])
            self.assertIs(deps["verify_firebase_revoked_checked"], firebase.return_value)
            firebase.assert_called_with(self.deps.firebase_admin_app, enabled=True)
            for key in ("admit_proof", "prove_attribution"):
                self.assertIs(deps[key], getattr(self.deps, key))
            ready = deps["prove_receipt_storage_ready"]
            self.assertFalse(ready(self.deps.db))
            self.deps.prove_receipt_storage_ready.assert_not_called()
            cache.return_value = object()
            self.assertTrue(ready(self.deps.db))
            self.deps.prove_receipt_storage_ready.return_value = False
            self.assertFalse(ready(self.deps.db))
            schedule.return_value.start.assert_called_once()
            app.close()
            schedule.return_value.close.assert_called_once()

    def test_refresh_runs_off_request_worker_and_stop_does_not_refresh(self):
        called = Event()
        cache = Mock()
        cache.refresh.side_effect = called.set
        cache.next_refresh_in.return_value = 3600
        worker = h._StatusRefresh(cache)
        self.addCleanup(worker.close)
        self.assertFalse(called.is_set())
        worker.start()
        self.assertTrue(called.wait(1))
        self.assertNotEqual(worker._thread.ident, __import__("threading").get_ident())
        worker.close()
        worker._thread.join(1)
        cache.refresh.assert_called_once()

    def test_render_existing_routes_and_optional_exact_visibility_paths(self):
        def request(app, path):
            out = []
            body = app({"PATH_INFO":path,"REQUEST_METHOD":"GET","wsgi.input":io.BytesIO()},
                       lambda status, headers:out.append(status))
            return out[0], b"".join(body)

        def worker(env, start):
            start("200 OK", [])
            return [b"existing health"]

        def visibility(env, start):
            start("403 Forbidden", [])
            return [b"existing auth"]

        default = create_render_wsgi(worker)
        opt = create_render_wsgi(worker, native_visibility=visibility)
        self.assertEqual(request(default, "/healthz"), ("200 OK", b"existing health"))
        self.assertEqual(request(opt, "/healthz"), ("200 OK", b"existing health"))
        for path in h.VISIBILITY_PATHS:
            self.assertEqual(request(default, path)[0], "404 Not Found")
            self.assertEqual(request(opt, path)[0], "403 Forbidden")
        self.assertEqual(request(opt, h.ROUTE + "/unexpected")[0], "404 Not Found")


if __name__ == "__main__":
    unittest.main()
