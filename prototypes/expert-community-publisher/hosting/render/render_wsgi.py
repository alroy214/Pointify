"""Render Free backup-only adapter for the shared Pointify Preview worker."""
from threading import BoundedSemaphore

from preview_mount import client_env, client_path, enabled, request_shape

DISPATCH = "/v2/community/expert/worker"
REGULAR_PROOF = "/api/expert/v2/regular/gallery-proof"
REGULAR_ASSETS = "/api/expert/v2/regular/gallery-assets"
CATALOG_TOP_THREE = "/api/expert/v2/gallery/top-three-snapshot"


def create_render_wsgi(worker, client=None, *, check_worker_bearer=None, regular_proof=None, catalog_snapshot=None):
    active = BoundedSemaphore(value=1)
    proof_active = BoundedSemaphore(value=1)
    catalog_active = BoundedSemaphore(value=1)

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
        if path == CATALOG_TOP_THREE:
            if catalog_snapshot is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return bounded(catalog_snapshot, environ, start_response, limit=catalog_active)
        if path in (REGULAR_PROOF, REGULAR_ASSETS):
            if regular_proof is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            # Keep proof work separate from Expert dispatch/render capacity.
            return bounded(regular_proof, environ, start_response, limit=proof_active)
        if type(path) is str and path.startswith("/api/expert/v2/"):
            if client is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return public_request(environ, start_response, path, method)
        if path not in ("/healthz", DISPATCH):
            return reply(start_response, "404 Not Found", b'{"error":"not_found"}')
        if (path, method) not in (("/healthz", "GET"), (DISPATCH, "POST")):
            return reply(start_response, "405 Method Not Allowed", b'{"error":"method_not_allowed"}')
        # Never derive this role from a header, JSON body, or query string.
        scoped = dict(environ, **{"pointify.host_role": "backup"})
        if path == "/healthz":
            return worker(scoped, start_response)
        if check_worker_bearer is not None and not check_worker_bearer(environ.get("HTTP_AUTHORIZATION")):
            return reply(start_response, "403 Forbidden", b'{"status":"forbidden"}')
        return bounded(worker, scoped, start_response)

    def public_request(environ, start_response, path, method):
        if environ.get("QUERY_STRING"):
            return reply(start_response, "400 Bad Request", b'{"status":"invalid_request"}')
        route = client_path(path)
        length, content_type = environ.get("CONTENT_LENGTH"), environ.get("CONTENT_TYPE")
        kind, error, count = request_shape(route, method,
            [] if length in (None, "") else [length], [] if not content_type else [content_type],
            transfer=environ.get("HTTP_TRANSFER_ENCODING"),
            encoding=environ.get("HTTP_CONTENT_ENCODING"))
        if error:
            labels = {400: "400 Bad Request", 404: "404 Not Found", 405: "405 Method Not Allowed"}
            return reply(start_response, labels[error], b'{"status":"invalid_request"}')
        payload = environ["wsgi.input"].read(count) if count else b""
        if len(payload) != count:
            return reply(start_response, "400 Bad Request", b'{"status":"invalid_request"}')
        scoped = client_env(method, route, payload, environ.get("HTTP_AUTHORIZATION", ""))
        if kind in ("dispatch", "regular-finalize"):
            return bounded(client, scoped, start_response)
        return client(scoped, start_response)

    def bounded(target, scoped, start_response, *, limit=active):
        def dispatch():
            if not limit.acquire(blocking=False):
                yield from reply(start_response, "503 Service Unavailable", b'{"error":"busy"}')
                return
            body = None
            try:
                body = target(scoped, start_response)
                yield from body
            finally:
                try:
                    if body is not None and hasattr(body, "close"):
                        body.close()
                finally:
                    limit.release()

        return dispatch()

    return app


def create_app(*, catalog_snapshot_configured=False):
    import os
    from functools import lru_cache
    from time import monotonic
    from preview_mount import PROJECT, adc_supplier, make_client_wsgi, trusted_worker_bearer

    worker_enabled = os.getenv("POINTIFY_WORKER_ENABLED") == "1"
    if worker_enabled:
        from pointify_recipe_worker import create_wsgi
        supplier = adc_supplier()
        worker = create_wsgi(supplier)
    else:
        supplier = None
        worker = staged_worker()

    @lru_cache(maxsize=1)
    def gateway():
        return make_client_wsgi(supplier or adc_supplier(), "backup",
                                worker=worker if worker_enabled else None)

    def client(env, start):
        # A missing ADC configuration doesn't break the staged health endpoint.
        try:
            return gateway()(env, start)
        except Exception:
            payload = b'{"status":"unavailable"}'
            start("503 Service Unavailable", [("Content-Type", "application/json"),
                  ("Cache-Control", "no-store"), ("Content-Length", str(len(payload)))])
            return [payload]

    @lru_cache(maxsize=1)
    def preview_token_supplier():
        return supplier or adc_supplier()

    @lru_cache(maxsize=1)
    def regular_proof_gateway():
        from firestore_server import Firestore
        from regular_gallery_github_read import make_github_regular_gallery_read

        # ADC is obtained only when the authenticated gate actually reads Firestore.
        def db_for_lookup():
            return Firestore(
                PROJECT, oauth_token=lambda: preview_token_supplier()(),
                read_deadline=monotonic() + 8,
            )

        return make_github_regular_gallery_read(db_for_lookup(), enabled=True, read_db=db_for_lookup)

    def regular_proof(env, start):
        try:
            return regular_proof_gateway()(env, start)
        except Exception:
            payload = b'{"status":"unavailable"}'
            start("503 Service Unavailable", [("Content-Type", "application/json"),
                  ("Cache-Control", "no-store"), ("Content-Length", str(len(payload)))])
            return [payload]

    @lru_cache(maxsize=1)
    def catalog_gateway():
        from firestore_server import Firestore
        from regular_gallery_github_catalog import make_github_gallery_catalog

        def db_for_catalog():
            return Firestore(
                PROJECT, oauth_token=lambda: preview_token_supplier()(),
                read_deadline=monotonic() + 40, catalog_snapshot=True,
            )

        return make_github_gallery_catalog(db_for_catalog, enabled=True)

    def catalog(env, start):
        try:
            return catalog_gateway()(env, start)
        except Exception:
            payload = b'{"status":"unavailable"}'
            start("503 Service Unavailable", [("Content-Type", "application/json"),
                  ("Cache-Control", "no-store"), ("Content-Length", str(len(payload)))])
            return [payload]

    preview_enabled = enabled()
    return create_render_wsgi(
        worker, client if preview_enabled else None,
        check_worker_bearer=trusted_worker_bearer if worker_enabled else None,
        regular_proof=regular_proof if preview_enabled else None,
        catalog_snapshot=catalog if preview_enabled and catalog_snapshot_configured is True else None,
    )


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
