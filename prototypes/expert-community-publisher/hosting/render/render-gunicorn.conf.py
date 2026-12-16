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
