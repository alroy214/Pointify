"""Render Free backup-only adapter for the shared Pointify Preview worker."""
from threading import BoundedSemaphore

DISPATCH = "/v2/community/expert/worker"


def create_render_wsgi(worker):
    active = BoundedSemaphore(value=1)

    def reply(start, status, body):
        headers = [("Content-Type", "application/json"), ("Cache-Control", "no-store"),
                   ("Content-Length", str(len(body))), ("X-Content-Type-Options", "nosniff")]
        if status.startswith("503"):
            headers.append(("Retry-After", "10"))
        start(status, headers)
        return [body]

    def app(environ, start_response):
        path = environ.get("PATH_INFO")
        method = environ.get("REQUEST_METHOD")
        if path not in ("/healthz", DISPATCH):
            return reply(start_response, "404 Not Found", b'{"error":"not_found"}')
        if (path, method) not in (("/healthz", "GET"), (DISPATCH, "POST")):
            return reply(start_response, "405 Method Not Allowed", b'{"error":"method_not_allowed"}')
        # Never derive this role from a header, JSON body, or query string.
        scoped = dict(environ, **{"pointify.host_role": "backup"})
        if path == "/healthz":
            return worker(scoped, start_response)
        def dispatch():
            if not active.acquire(blocking=False):
                yield from reply(start_response, "503 Service Unavailable", b'{"error":"busy"}')
                return
            body = None
            try:
                body = worker(scoped, start_response)
                yield from body
            finally:
                try:
                    if body is not None and hasattr(body, "close"):
                        body.close()
                finally:
                    active.release()

        return dispatch()

    return app


def create_app():
    import os

    if os.getenv("POINTIFY_WORKER_ENABLED") != "1":
        return create_render_wsgi(staged_worker())
    from pointify_recipe_worker import create_wsgi

    return create_render_wsgi(create_wsgi())


def staged_worker():
    """Keep Preview inactive until separate Render credentials are available."""
    from pathlib import Path
    from pointify_sprite_renderer import PointifySpriteRenderer

    assets = Path(__file__).parent / "verified_assets"
    PointifySpriteRenderer(assets, assets / "pointify-mp1.so")

    def app(env, start):
        if env["PATH_INFO"] == "/healthz":
            status = "200 OK"
            body = b'{"status":"staged","model_verified":true,"worker_enabled":false}'
        else:
            status = "503 Service Unavailable"
            body = b'{"status":"worker_disabled"}'
        start(status, [("Content-Type", "application/json"), ("Cache-Control", "no-store"),
                       ("Content-Length", str(len(body)))])
        return [body]
    return app
