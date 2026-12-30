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


_FORK_FAILURES = frozenset(("pid_relation","arbiter_worker_count","preload_on"))


def _actual_reason(worker):
    pid, ppid = os.getpid(), os.getppid()
    commit = _commit()
    if commit is None:
        return None,"scope_invalid"
    if not (pid != ppid and ppid > 1 and getattr(worker,"pid",None) == pid):
        return None,"pid_relation"
    if not getattr(worker,"pointify_fork_witness",None) == (pid,ppid):
        # A fixed enum from the actual post_fork hook only, never raw fields.
        reason = getattr(worker,"pointify_fork_reason",None)
        return None,reason if type(reason) is str and reason in _FORK_FAILURES else "fork_witness_missing"
    if not (type(getattr(worker.cfg,"workers",None)) is int and worker.cfg.workers == 1):
        return None,"worker_cfg_count"
    preload = getattr(worker.cfg,"preload_app",None)
    if preload is not False:
        return None,"preload_unset" if preload is None else "preload_on"
    if not callable(worker.wsgi):
        return None,"wsgi_unavailable"
    if not getattr(worker.wsgi,"pointify_app_created_pid",None) == pid:
        return None,"factory_pid_mismatch"
    return (commit,pid,ppid),"ready"


def _actual(worker):
    return _actual_reason(worker)[0]


def record_initialized(worker):
    """Called only by the actual Gunicorn post_worker_init hook."""
    global _witness
    _witness = None
    commit = _commit()
    reason = "hook_exception"
    try:
        value, reason = _actual_reason(worker)
        if value is not None:
            _witness = (worker,value)
    except Exception:
        pass
    # Finite status, exact deployment commit and reason enum only.
    return ("ready" if _witness is not None else "not_ready",commit or "unavailable",reason)


def ready():
    try:
        return _witness is not None and _actual(_witness[0]) == _witness[1]
    except Exception:
        return False
