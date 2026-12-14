"""Offline checks for the exact Render Gunicorn startup handoff."""
import importlib.util
import os
from pathlib import Path
from types import ModuleType, SimpleNamespace
from unittest import TestCase, mock

import preview_visibility_startup as startup

_SHA = "a" * 40
_READY_ENV = {
    "POINTIFY_RENDER_NATIVE_VISIBILITY": "1",
    "RENDER": "true",
    "RENDER_SERVICE_ID": "srv-dcdmtdnlot8c73926ue0",
    "GOOGLE_CLOUD_PROJECT": "pointify-community-preview",
    "RENDER_GIT_COMMIT": _SHA,
    "POINTIFY_RENDER_VISIBILITY_COMMIT": _SHA,
}
_PATH = "/v2/community/account/visibility"


class FixtureDependencies:
    worker_pid = os.getpid()


def worker_fixture():
    return SimpleNamespace(pid=os.getpid(), ppid=os.getppid(),
                           cfg=SimpleNamespace(workers=1, preload_app=False),
                           wsgi=mock.Mock(pointify_app_created_pid=os.getpid()))


class StartupTest(TestCase):
    def setUp(self):
        self.worker = worker_fixture()
        self.base = self.worker.wsgi
        self.native = mock.Mock()
        self.prepare = mock.Mock(return_value=FixtureDependencies())
        self.ready = mock.Mock(return_value=True)
        self.open = mock.Mock(return_value=self.native)
        self.approval = startup.ReviewedVisibilityStartup(self.prepare, self.ready)
        host = ModuleType("preview_visibility_host")
        host.PreviewVisibilityDependencies = FixtureDependencies
        host.VISIBILITY_PATHS = frozenset((_PATH, _PATH + "/challenge", _PATH + "/issue"))
        wsgi = ModuleType("render_wsgi")
        wsgi.open_preview_visibility = self.open
        self.addCleanup(mock.patch.stopall)
        mock.patch.dict("sys.modules", {"preview_visibility_host": host, "render_wsgi": wsgi}).start()
        mock.patch("atexit.register").start()

    def _install(self, env=None):
        with mock.patch.dict(os.environ, env if env is not None else _READY_ENV, clear=True):
            return startup.install_reviewed_visibility(self.worker, self.approval)

    def test_actual_gunicorn_config_hook_is_default_off_even_when_flag_is_present(self):
        config = Path(__file__).parent / "render" / "render-gunicorn.conf.py"
        spec = importlib.util.spec_from_file_location("pointify_test_gunicorn_config", config)
        module = importlib.util.module_from_spec(spec)
        with mock.patch.dict(os.environ, _READY_ENV | {"PORT": "8080"}, clear=True):
            spec.loader.exec_module(module)
            module.post_worker_init(self.worker)
        self.assertIs(self.worker.wsgi, self.base)
        self.prepare.assert_not_called()
        self.open.assert_not_called()

    def test_disabled_wrong_preview_deployment_and_emulators_never_resolve_dependencies(self):
        cases = (
            {},
            _READY_ENV | {"POINTIFY_RENDER_NATIVE_VISIBILITY": "0"},
            _READY_ENV | {"GOOGLE_CLOUD_PROJECT": "pointify-community-production"},
            _READY_ENV | {"RENDER_SERVICE_ID": "srv-other"},
            _READY_ENV | {"POINTIFY_RENDER_VISIBILITY_COMMIT": "b" * 40},
            _READY_ENV | {"FIRESTORE_EMULATOR_HOST": "127.0.0.1:8080"},
            _READY_ENV | {"FIREBASE_AUTH_EMULATOR_HOST": "127.0.0.1:9099"},
        )
        for env in cases:
            with self.subTest(env=env):
                self.assertFalse(self._install(env))
                self.assertIs(self.worker.wsgi, self.base)
        self.prepare.assert_not_called()
        self.open.assert_not_called()

    def test_wrong_worker_preload_and_multiple_workers_fail_before_initialization(self):
        for worker in (
            SimpleNamespace(**(vars(self.worker) | {"pid": 0})),
            SimpleNamespace(**(vars(self.worker) | {"ppid": 0})),
            SimpleNamespace(**(vars(self.worker) | {"cfg": SimpleNamespace(workers=1, preload_app=True)})),
            SimpleNamespace(**(vars(self.worker) | {"cfg": SimpleNamespace(workers=2, preload_app=False)})),
        ):
            self.worker = worker
            self.assertFalse(self._install())
            self.assertIs(self.worker.wsgi, self.base)
        self.prepare.assert_not_called()

    def test_missing_unready_or_throwing_dependencies_leave_original_service(self):
        self.prepare.return_value = None
        self.assertFalse(self._install())
        self.prepare.return_value = FixtureDependencies()
        self.ready.return_value = False
        self.assertFalse(self._install())
        self.ready.return_value = True
        self.open.side_effect = RuntimeError("not available")
        self.assertFalse(self._install())
        self.assertIs(self.worker.wsgi, self.base)

    def test_approved_fixture_wraps_only_the_exact_privacy_paths(self):
        self.assertTrue(self._install())
        self.prepare.assert_called_once_with(self.worker.pid)
        for path in (_PATH, _PATH + "/challenge", _PATH + "/issue"):
            self.assertIs(self.worker.wsgi({"PATH_INFO": path}, None), self.native.return_value)
        for path in ("/healthz", "/api/expert/v2/dispatch-exact-v1", _PATH + "/anything-else"):
            self.assertIs(self.worker.wsgi({"PATH_INFO": path}, None), self.base.return_value)
        self.assertEqual(self.native.call_count, 3)
        self.assertEqual(self.base.call_count, 3)
        with mock.patch.object(startup.os, "getpid", return_value=0):
            self.assertIs(self.worker.wsgi({"PATH_INFO": _PATH}, None), self.base.return_value)
        self.assertEqual(self.native.call_count, 3)
