import os

port = int(os.environ["PORT"])
if port < 1024 or port > 65535 or port in (18012, 18013, 19099):
    raise ValueError("unexpected Render PORT")

bind = f"0.0.0.0:{port}"
workers = 1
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


# Only a separately reviewed source change can provide the actual approved
# Preview input record here. Operator env flags cannot register authority.
REVIEWED_VISIBILITY_INPUTS = None


def post_worker_init(worker):
    if REVIEWED_VISIBILITY_INPUTS is None:
        return
    try:
        from preview_visibility_activation import build_reviewed_render_visibility
        from preview_visibility_startup import install_reviewed_visibility

        install_reviewed_visibility(worker, build_reviewed_render_visibility(REVIEWED_VISIBILITY_INPUTS))
    except Exception:
        # Failed optional setup must not disable the existing Expert worker.
        return
