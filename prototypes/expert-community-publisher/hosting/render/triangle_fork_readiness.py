"""Process-local actual Gunicorn readiness witness; no provider I/O."""
import os
import re

_SERVICE = "srv-dcdmtdnlot8c73926ue0"
_PROJECT = "pointify-community-preview"
_witness = None


def _commit():
    value = os.getenv("RENDER_GIT_COMMIT", "")
    if (os.getenv("RENDER") == "true"
            and os.getenv("RENDER_SERVICE_ID") == _SERVICE
            and os.getenv("GOOGLE_CLOUD_PROJECT") == _PROJECT
            and not os.getenv("FIRESTORE_EMULATOR_HOST")
            and not os.getenv("FIREBASE_AUTH_EMULATOR_HOST")
            and re.fullmatch(r"[0-9a-f]{40}", value)):
        return value
    return None


def _actual(worker):
    pid, ppid = os.getpid(), os.getppid()
    commit = _commit()
    if (commit is not None and pid != ppid and ppid > 1
            and getattr(worker, "pid", None) == pid
            and getattr(worker, "pointify_fork_witness", None) == (pid, ppid)
            and type(getattr(worker.cfg, "workers", None)) is int
            and worker.cfg.workers == 1
            and getattr(worker.cfg, "preload_app", None) is False
            and callable(worker.wsgi)
            and getattr(worker.wsgi, "pointify_app_created_pid", None) == pid):
        return commit, pid, ppid
    return None


def record_initialized(worker):
    """Called only by the actual Gunicorn post_worker_init hook."""
    global _witness
    _witness = None
    commit = _commit()
    try:
        value = _actual(worker)
        if value is not None:
            _witness = (worker, value)
    except Exception:
        pass
    # Finite status and exact deployment commit only; no IDs or payloads.
    return ("ready" if _witness is not None else "not_ready", commit or "unavailable")


def ready():
    try:
        return _witness is not None and _actual(_witness[0]) == _witness[1]
    except Exception:
        return False
