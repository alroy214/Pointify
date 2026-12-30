import os

port = int(os.environ["PORT"])
if port < 1024 or port > 65535 or port in (18012, 18013, 19099):
    raise ValueError("unexpected Render PORT")

bind = f"0.0.0.0:{port}"
workers = 1
preload_app = False
worker_class = "gthread"
threads = 2
timeout = 150
graceful_timeout = 25
keepalive = 2
accesslog = None
errorlog = "-"
limit_request_line = 2048
limit_request_fields = 30
limit_request_field_size = 8190


# Gunicorn's post_fork receives the actual arbiter and worker in the child.
# Pin the process relation there, before application/JVM initialization.
def post_fork(server, worker):
    if not (worker.pid == os.getpid() and server.pid == os.getppid()
            and worker.pid != server.pid):
        worker.pointify_fork_reason = "pid_relation"
    elif server.num_workers != 1:
        worker.pointify_fork_reason = "arbiter_worker_count"
    elif not (worker.cfg.preload_app is False or worker.cfg.preload_app is None):
        worker.pointify_fork_reason = "preload_on"
    else:
        worker.pointify_fork_witness = (worker.pid, server.pid)
        worker.pointify_fork_reason = "ready"

# The exact Preview service and explicit operator plan are required. The normal
# Expert worker remains unchanged when privacy cannot safely be mounted.
def post_worker_init(worker):
    import logging

    # Observe the real post-fork configuration even with the diagnostic off.
    # Never alter Gunicorn flags, worker topology or existing visibility scope.
    logger = logging.getLogger("gunicorn.error")
    try:
        from triangle_fork_readiness import record_initialized
        phase, commit, reason = record_initialized(worker)
        logger.info("[pointify-triangle-fork] %s commit=%s reason=%s",phase,commit,reason)
    except Exception:
        logger.info("[pointify-triangle-fork] not_ready commit=unavailable reason=hook_exception")

    if os.environ.get("POINTIFY_RENDER_NATIVE_VISIBILITY") != "1":
        return
    logger = logging.getLogger("gunicorn.error")
    def note(phase):
        logger.info("[pointify-visibility] %s", phase)
    try:
        from preview_visibility_activation import compose_render_preview_from_approved_plan
        from preview_visibility_startup import install_reviewed_visibility

        approval = compose_render_preview_from_approved_plan(os.environ, note)
        if approval is not None:
            active = install_reviewed_visibility(worker, approval, note=note)
            note("active" if active else "runtime_readiness_not_met")
    except Exception:
        note("runtime_initialization_failed")
