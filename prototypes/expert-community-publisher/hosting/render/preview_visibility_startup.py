"""Render Preview composition owner. No authority is registered in this source."""
from dataclasses import dataclass
import os
import re
from typing import Callable

_PROJECT = "pointify-community-preview"
_SERVICE = "srv-dcdmtdnlot8c73926ue0"
_SHA = re.compile(r"[0-9a-f]{40}")


@dataclass(frozen=True, slots=True)
class ReviewedVisibilityStartup:
    prepare_dependencies: Callable[[int], object]
    verify_readiness: Callable[[object], bool]


def _app_loaded_after_fork(worker):
    preload = getattr(worker.cfg, "preload_app", None)
    # Gunicorn treats an unset boolean as off; require independent process
    # evidence that the real WSGI factory ran inside this exact child.
    return ((preload is False or preload is None)
            and getattr(worker.wsgi, "pointify_app_created_pid", None) == os.getpid())


def _scope_is_valid(worker, approval):
    return (
        type(approval) is ReviewedVisibilityStartup
        and os.getenv("POINTIFY_RENDER_NATIVE_VISIBILITY") == "1"
        and os.getenv("RENDER") == "true"
        and os.getenv("RENDER_SERVICE_ID") == _SERVICE
        and os.getenv("GOOGLE_CLOUD_PROJECT") == _PROJECT
        and not os.getenv("FIRESTORE_EMULATOR_HOST")
        and not os.getenv("FIREBASE_AUTH_EMULATOR_HOST")
        and _SHA.fullmatch(os.getenv("RENDER_GIT_COMMIT", ""))
        and os.getenv("RENDER_GIT_COMMIT") == os.getenv("POINTIFY_RENDER_VISIBILITY_COMMIT")
        and getattr(worker, "pid", None) == os.getpid()
        and (getattr(worker, "ppid", None) == os.getppid()
             or getattr(worker, "pointify_fork_witness", None) == (os.getpid(), os.getppid()))
        and os.getppid() != os.getpid()
        and getattr(worker.cfg, "workers", None) == 1
        and _app_loaded_after_fork(worker)
        and callable(worker.wsgi)
        and callable(approval.prepare_dependencies)
        and callable(approval.verify_readiness)
    )


def install_reviewed_visibility(worker, approval=None, *, note=lambda _: None):
    """Gunicorn post_worker_init hook; do not replace or restart the Expert application."""
    if approval is None:
        return False
    phase = "worker_scope"
    try:
        if not _scope_is_valid(worker, approval):
            if type(approval) is not ReviewedVisibilityStartup:
                note("worker_scope_approval_type")
            elif getattr(worker, "pid", None) != os.getpid():
                note("worker_scope_pid")
            elif (getattr(worker, "ppid", None) != os.getppid()
                  and getattr(worker, "pointify_fork_witness", None) != (os.getpid(), os.getppid())):
                note("worker_scope_fork_witness")
            elif getattr(worker.cfg, "workers", None) != 1:
                note("worker_scope_concurrency")
            elif getattr(worker.cfg, "preload_app", None) is True:
                note("worker_scope_preload_flag_on")
            elif not _app_loaded_after_fork(worker):
                note("worker_scope_app_not_created_in_worker")
            elif not callable(worker.wsgi):
                note("worker_scope_wsgi")
            else:
                note("worker_scope_environment")
            return False
        phase = "composition_import"
        from atexit import register
        from preview_visibility_host import PreviewVisibilityDependencies, VISIBILITY_PATHS
        from render_wsgi import open_preview_visibility

        phase = "dependency_binding"
        pid = os.getpid()
        deps = approval.prepare_dependencies(pid)
        if type(deps) is not PreviewVisibilityDependencies or deps.worker_pid != pid:
            note("dependency_binding_rejected")
            return False
        phase = "firestore_readiness"
        if approval.verify_readiness(deps) is not True:
            note("firestore_readiness_rejected")
            return False
        phase = "native_jvm_and_ingress"
        native = open_preview_visibility(deps)
        if native is None:
            note("native_jvm_or_ingress_rejected")
            return False
        phase = "route_mount"
        base = worker.wsgi

        def app(env, start):
            path = env.get("PATH_INFO")
            if os.getpid() == pid and type(path) is str and path in VISIBILITY_PATHS:
                return native(env, start)
            return base(env, start)

        register(native.close)
        worker.wsgi = app
        return True
    except Exception:
        # Optional Privacy must not break existing health, Expert reads or dispatch.
        # Provider exceptions can contain credential details; do not emit them.
        note(phase + "_exception")
        return False
