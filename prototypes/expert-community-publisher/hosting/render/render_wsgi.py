"""Render Free backup-only adapter for the shared Pointify Preview worker."""
import logging
import re
from threading import BoundedSemaphore, Lock
from time import monotonic as _clock

from preview_mount import client_env, client_path, enabled, request_shape

DISPATCH = "/v2/community/expert/worker"
REGULAR_PROOF = "/api/expert/v2/regular/gallery-proof"
REGULAR_ASSETS = "/api/expert/v2/regular/gallery-assets"
CATALOG_TOP_THREE = "/api/expert/v2/gallery/top-three-snapshot"
SELECTED_LIBRARY = "/api/expert/v2/gallery/library-selected-regular"
CREATOR_REGULAR_INVENTORY = "/api/expert/v2/gallery/library-creator-regular-inventory"
NATIVE_OWNER_ALLOCATION_PREFLIGHT = "/api/expert/v2/gallery/native-owner-allocation-preflight"
TRIANGLE_MASKED_DIAGNOSTIC = "/api/expert/v2/gallery/library-triangle-masked-diagnostic"
_TRIANGLE_DIAGNOSTIC_RUNTIME = "POINTIFY_RENDER_TRIANGLE_MASKED_READ_ONCE_V1"
_TRIANGLE_DIAGNOSTIC_RUN_ID = "POINTIFY_RENDER_TRIANGLE_MASKED_READ_RUN_ID"
_TRIANGLE_DIAGNOSTIC_RUN_SHA = "POINTIFY_RENDER_TRIANGLE_MASKED_READ_RUN_SHA"
_TRIANGLE_DIAGNOSTIC_EXPIRES = "POINTIFY_RENDER_TRIANGLE_MASKED_READ_EXPIRES_EPOCH"
CURRENT_REGULAR_EVENT = "/api/expert/v2/gallery/library-current-regular-event"
CURRENT_REGULAR_REVIEW = "/api/expert/v2/gallery/current-regular-review"
_CURRENT_REGULAR_REVIEW_RUNTIME = "POINTIFY_RENDER_GALLERY_CURRENT_REGULAR_REVIEW_V1"
CREATOR_REGULAR_RECOVERY_ASSET = "/api/expert/v2/gallery/library-creator-regular-recovery-asset"
LIBRARY_PATHS = ("/api/expert/v2/gallery/library-manifest", "/api/expert/v2/gallery/library-asset",
                 "/api/expert/v2/gallery/library-catalog", "/api/expert/v2/gallery/library-bundle")
_CREATOR_GUEST_RUNTIME = "POINTIFY_RENDER_CREATOR_PORTFOLIO_GUEST_V1"
_EXPERT_CREATOR_SOURCE_ALIAS = "POINTIFY_RENDER_EXPERT_CREATOR_SOURCE_ALIAS_V1"
_REGULAR_CREATOR_SHARE = "POINTIFY_RENDER_REGULAR_CREATOR_SHARE_V1"
_CREATOR_PINNED_PORTFOLIO = "POINTIFY_RENDER_CREATOR_PORTFOLIO_PINNED_READ_V1"
_LIBRARY_RUNTIME = "POINTIFY_RENDER_GALLERY_LIBRARY_OIDC_V1"
_CATALOG_RUNTIME = "POINTIFY_RENDER_GALLERY_TOP_THREE_OIDC_V1"
_SENDER_RUNTIME = "POINTIFY_RENDER_REGULAR_GALLERY_DISPATCH_V1"
_SENDER_SECRET = "POINTIFY_RENDER_POINTIFY_ACTIONS_DISPATCH_TOKEN_V1"
LEGACY_MIGRATION = "/api/expert/v2/gallery/legacy-regular-migration"
LEGACY_OWNER_REPAIR_PATHS = ("/api/expert/v2/gallery/legacy-regular-review",
                             "/api/expert/v2/gallery/legacy-regular-repair")
_OWNER_REPAIR_RUNTIME = "POINTIFY_RENDER_LEGACY_REGULAR_OWNER_REPAIR_V1"
_OWNER_REPAIR_WORKFLOW_SHA = "POINTIFY_RENDER_LEGACY_OWNER_WORKFLOW_SHA"
_LIBRARY_WRITER_RUNTIME = "POINTIFY_RENDER_GALLERY_LIBRARY_WRITER_OIDC_V1"
_SELECTED_LIBRARY_RUNTIME = "POINTIFY_RENDER_GALLERY_SELECTED_REGULAR_WRITER_V1"
_CREATOR_REGULAR_INVENTORY_RUNTIME = "POINTIFY_RENDER_GALLERY_CREATOR_REGULAR_INVENTORY_V1"
_NATIVE_OWNER_PREFLIGHT_RUNTIME = "POINTIFY_RENDER_NATIVE_OWNER_ALLOCATION_PREFLIGHT_V1"
_NATIVE_OWNER_CANDIDATE_SHA = "POINTIFY_RENDER_NATIVE_OWNER_CANDIDATE_SHA256"
_NATIVE_OWNER_REVIEW_SHA = "POINTIFY_RENDER_NATIVE_OWNER_PREFLIGHT_RUN_SHA"
_NATIVE_OWNER_RUN_ID = "POINTIFY_RENDER_NATIVE_OWNER_PREFLIGHT_RUN_ID"
_CREATOR_INVENTORY_ALIAS = "POINTIFY_RENDER_GALLERY_CREATOR_INVENTORY_ALIAS"
_CURRENT_REGULAR_EVENT_RUNTIME = "POINTIFY_RENDER_GALLERY_REGULAR_EVENT_V2"
_TYPED_REGULAR_EVENT_SENDER_RUNTIME = "POINTIFY_RENDER_GALLERY_REGULAR_EVENT_V2_TYPED_SENDER"
_EVENT_APP_SENDER_RUNTIME = "POINTIFY_RENDER_GALLERY_EVENT_APP_SENDER_V1"
_CREATOR_REGULAR_RECOVERY_RUNTIME = "POINTIFY_RENDER_GALLERY_CREATOR_REGULAR_RECOVERY_ASSET_V1"
_REVIEWED_RECOVERY_ALIAS = "ad0ba6aab6c0b3c0ce02e5294a93dab8"
_LEGACY_MIGRATION_RUNTIME = "POINTIFY_RENDER_LEGACY_REGULAR_MIGRATION_V1"
_LEGACY_APPROVED_DESIGNS = "POINTIFY_RENDER_LEGACY_REGULAR_APPROVED_DESIGNS"
_PREVIEW_RENDER = {
    "RENDER": "true",
    "RENDER_SERVICE_ID": "srv-dcdmtdnlot8c73926ue0",
    "RENDER_EXTERNAL_URL": "https://pointify-expert-preview-backup.onrender.com",
}


def _configured_gallery_runtime(env, preview_enabled):
    """Only the reviewed Render service can opt in; dormant modes never read secrets."""
    if preview_enabled is not True or any(env.get(key) != value for key, value in _PREVIEW_RENDER.items()):
        return False, None
    catalog = env.get(_CATALOG_RUNTIME) == "1"
    if env.get(_SENDER_RUNTIME) != "1":
        return catalog, None
    token = env.get(_SENDER_SECRET)
    if not token:
        return catalog, None
    # An explicitly provisioned secret is needed here; its authorization is enforced by GitHub,
    # not by its spelling or presence. Do not use historical/shared secrets as fallbacks.
    return catalog, lambda: token


_CATALOG_FAILURE_PHASES = frozenset({
    "backend-init", "transaction-open", "configuration", "regular-scan", "expert-scan",
    "guest-discovery", "guest-before", "guest-after",
    "regular-visibility-proof", "expert-visibility-proof", "publication-date",
    "expert-attribution-query", "expert-private-review", "expert-owner-gate",
    "regular-exact-asset", "regular-legacy-sidecars", "expert-exact-asset", "transaction-close", "output-proof",
})
_CATALOG_FAILURE_REASONS = frozenset({
    "unavailable", "backend-access", "local-scope", "read-limit", "read-timeout",
    "backend-precondition", "backend-quota", "backend-error", "backend-transport",
    "missing-publication-date", "original-unavailable",
    "library-wall-deadline", "guest-worker-failed", "guest-proof-mismatch",
    "regular-legacy-witness-capacity",
})
_catalog_log_lock = Lock()
_catalog_log_last = {}


def _catalog_backend_denial(phase, reason, *, flow="catalog"):
    if (flow not in ("catalog", "library") or phase not in _CATALOG_FAILURE_PHASES
            or reason not in _CATALOG_FAILURE_REASONS):
        return
    with _catalog_log_lock:
        now = _clock()
        key = (flow, phase, reason)
        if now - _catalog_log_last.get(key, float("-inf")) < 60:
            return
        _catalog_log_last[key] = now
    logging.getLogger("gunicorn.error").warning("%s-read-unavailable phase=%s reason=%s", flow, phase, reason)


def _library_backend_denial(phase, reason):
    _catalog_backend_denial(phase, reason, flow="library")


def _read_installed_guest_expert(client, ident):
    """Call the identical public client and policy without a self-request to Gunicorn."""
    from firebase_gallery_catalog import Unavailable
    from firebase_library_exact_top import MAX_FILE_BYTES

    if type(ident) is not str or re.fullmatch(r"[a-f0-9]{64}", ident) is None:
        raise Unavailable()
    route = client_path("/api/expert/v2/public/" + ident)
    if request_shape(route, "GET", [], []) != ("get", 0, 0):
        raise Unavailable()
    reply = {}

    def start(status, headers):
        if reply or type(status) is not str:
            raise Unavailable()
        reply["status"] = status
        reply["headers"] = tuple((key.lower(), value) for key, value in headers)

    # Never forward the incoming writer/reviewer token or a caller identity.
    response = client(client_env("GET", route, b"", ""), start)
    try:
        # Exact mounted Expert gateway returns one bounded PNG. Reject any
        # widened or nonbinary response instead of reading arbitrary content.
        if reply.get("status") != "200 OK" or type(response) is not list or len(response) != 1:
            raise Unavailable()
        mime = [value for key, value in reply["headers"] if key == "content-type"]
        lengths = [value for key, value in reply["headers"] if key == "content-length"]
        png = response[0]
        if (mime != ["image/png"] or any(key == "content-encoding" for key, _ in reply["headers"])
                or type(png) is not bytes or not 1 <= len(png) <= MAX_FILE_BYTES
                or lengths != [str(len(png))]):
            raise Unavailable()
        return png
    finally:
        if callable(getattr(response, "close", None)):
            response.close()


def create_render_wsgi(worker, client=None, *, check_worker_bearer=None, native_visibility=None, gallery=None,
                       regular_proof=None, catalog_snapshot=None, library_snapshot=None, legacy_migration=None,
                       creator_guest=None, legacy_owner_repair=None, selected_library=None, creator_regular_inventory=None,
                       current_regular_event=None, current_regular_review=None,
                       creator_regular_recovery_asset=None, native_owner_allocation=None, triangle_diagnostic=None):
    active = BoundedSemaphore(value=1)
    proof_active = BoundedSemaphore(value=1)
    catalog_active = BoundedSemaphore(value=1)
    library_active = BoundedSemaphore(value=1)
    creator_active = BoundedSemaphore(value=1)
    legacy_migration_active = BoundedSemaphore(value=1)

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
        if type(path) is str and path.startswith("/api/expert/v2/creator/"):
            if creator_guest is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return bounded(creator_guest, environ, start_response, limit=creator_active)
        if path in LEGACY_OWNER_REPAIR_PATHS:
            if legacy_owner_repair is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return bounded(legacy_owner_repair, environ, start_response, limit=legacy_migration_active)
        if path == LEGACY_MIGRATION:
            if legacy_migration is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return bounded(legacy_migration, environ, start_response, limit=legacy_migration_active)
        if path == CURRENT_REGULAR_REVIEW:
            if current_regular_review is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return bounded(current_regular_review, environ, start_response, limit=library_active)
        if path == CURRENT_REGULAR_EVENT:
            if current_regular_event is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return bounded(current_regular_event, environ, start_response, limit=library_active)
        if path == CREATOR_REGULAR_RECOVERY_ASSET:
            if creator_regular_recovery_asset is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return bounded(creator_regular_recovery_asset, environ, start_response, limit=library_active)
        if path == TRIANGLE_MASKED_DIAGNOSTIC:
            if triangle_diagnostic is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return bounded(triangle_diagnostic, environ, start_response, limit=library_active)
        if path == NATIVE_OWNER_ALLOCATION_PREFLIGHT:
            if native_owner_allocation is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return bounded(native_owner_allocation, environ, start_response, limit=library_active)
        if path == CREATOR_REGULAR_INVENTORY:
            if creator_regular_inventory is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return bounded(creator_regular_inventory, environ, start_response, limit=library_active)
        if path == SELECTED_LIBRARY:
            if selected_library is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            # Share the existing protected library admission lane.
            return bounded(selected_library, environ, start_response, limit=library_active)
        if path in LIBRARY_PATHS:
            if library_snapshot is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return bounded(library_snapshot, environ, start_response, limit=library_active)
        if path == CATALOG_TOP_THREE:
            if catalog_snapshot is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            return bounded(catalog_snapshot, environ, start_response, limit=catalog_active)
        if path in (REGULAR_PROOF, REGULAR_ASSETS):
            if regular_proof is None:
                return reply(start_response, "404 Not Found", b'{"status":"not_found"}')
            # Keep proof work separate from Expert dispatch/render capacity.
            return bounded(regular_proof, environ, start_response, limit=proof_active)
        if native_visibility is not None:
            from preview_visibility_host import VISIBILITY_PATHS
            if type(path) is str and path in VISIBILITY_PATHS:
                return native_visibility(environ, start_response)
        if type(path) is str and path.startswith("/api/expert/v2/gallery") and gallery is not None:
            return bounded(gallery, environ, start_response)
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
        if kind == "dispatch":
            # Preserve a supplied precondition, including empty/combined invalid values.
            if "HTTP_X_POINTIFY_EXPECTED_JOB" in environ:
                scoped["HTTP_X_POINTIFY_EXPECTED_JOB"] = environ["HTTP_X_POINTIFY_EXPECTED_JOB"]
            return bounded(client, scoped, start_response)
        if kind in ("generation", "regular-finalize", "regular-replacement"):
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


def create_app(*, visibility_dependencies=None, regular_gallery_credential=None, catalog_snapshot_configured=False,
               creator_guest_configured=False):
    import os
    from functools import lru_cache
    from time import monotonic
    from preview_mount import PROJECT, adc_supplier, make_client_wsgi, trusted_worker_bearer

    preview_enabled = enabled()
    catalog_runtime, sender_runtime = _configured_gallery_runtime(os.environ, preview_enabled)
    if regular_gallery_credential is None:
        regular_gallery_credential = sender_runtime
    catalog_enabled = preview_enabled and (catalog_snapshot_configured is True or catalog_runtime)

    library_enabled = (preview_enabled and os.getenv(_LIBRARY_RUNTIME) == "1"
                       and all(os.environ.get(key) == value for key, value in _PREVIEW_RENDER.items()))

    library_writer_enabled = library_enabled and os.getenv(_LIBRARY_WRITER_RUNTIME) == "1"
    selected_library_enabled = (library_writer_enabled and os.getenv(_SELECTED_LIBRARY_RUNTIME) == "1"
                                and os.getenv(_CREATOR_GUEST_RUNTIME) == "1")
    creator_inventory_alias = os.getenv(_CREATOR_INVENTORY_ALIAS)
    creator_inventory_enabled = (library_enabled and os.getenv(_CREATOR_REGULAR_INVENTORY_RUNTIME) == "1"
                                 and os.getenv(_CREATOR_GUEST_RUNTIME) == "1" and type(creator_inventory_alias) is str
                                 and len(creator_inventory_alias) == 32
                                 and all(c in "0123456789abcdef" for c in creator_inventory_alias))
    # Separately armed one-run owner read purpose; current Preview/library/creator protections
    # remain mandatory. Missing candidate or run pins keep route absent, with no credential access.
    owner_candidate_sha = os.getenv(_NATIVE_OWNER_CANDIDATE_SHA, "")
    owner_review_sha = os.getenv(_NATIVE_OWNER_REVIEW_SHA, "")
    owner_run_id = os.getenv(_NATIVE_OWNER_RUN_ID, "")
    owner_allocation_enabled = (creator_inventory_enabled and os.getenv(_NATIVE_OWNER_PREFLIGHT_RUNTIME) == "1"
                                and re.fullmatch(r"[a-f0-9]{64}", owner_candidate_sha) is not None
                                and re.fullmatch(r"[a-f0-9]{40}", owner_review_sha) is not None
                                and re.fullmatch(r"[1-9][0-9]{0,18}", owner_run_id) is not None)
    # Distinct default-off exact owner read. No writer/dispatch/mutation control.
    # Read no pins or import the diagnostic unless explicitly enabled.
    triangle_enabled = (creator_inventory_enabled and creator_inventory_alias == _REVIEWED_RECOVERY_ALIAS
                        and os.getenv(_TRIANGLE_DIAGNOSTIC_RUNTIME) == "1")
    triangle_diagnostic = None
    creator_recovery_enabled = (creator_inventory_enabled and selected_library_enabled
                                and creator_inventory_alias == _REVIEWED_RECOVERY_ALIAS
                                and os.getenv(_CREATOR_REGULAR_RECOVERY_RUNTIME) == "1")
    event_writer_enabled = library_enabled and os.getenv("POINTIFY_RENDER_GALLERY_EVENT_LIBRARY_OIDC_V1") == "1"
    exact_regular_receiver_enabled = (event_writer_enabled and os.getenv(_CURRENT_REGULAR_EVENT_RUNTIME) == "1"
                                      and os.getenv(_EVENT_APP_SENDER_RUNTIME) == "1")
    current_review_enabled = (exact_regular_receiver_enabled and os.getenv(_CURRENT_REGULAR_REVIEW_RUNTIME) == "1"
                              and os.getenv(_TYPED_REGULAR_EVENT_SENDER_RUNTIME) == "1")
    migrate_enabled = (preview_enabled and os.getenv(_LEGACY_MIGRATION_RUNTIME) == "1"
                       and all(os.environ.get(key) == value for key, value in _PREVIEW_RENDER.items()))

    owner_repair_enabled = migrate_enabled and library_enabled and os.getenv(_OWNER_REPAIR_RUNTIME) == "1"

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
        from gallery_event_app_sender import configured_gallery_event_sender

        app_sender = configured_gallery_event_sender(os.environ, preview_enabled=preview_enabled)
        options = {} if regular_gallery_credential is None else {
            "regular_gallery_credential": regular_gallery_credential,
        }
        if app_sender is not None:
            options = {"regular_gallery_event_sender": app_sender, "expert_gallery_event_sender": app_sender}
        # The separate typed switch is off by default. When requested but not
        # fully configured, retain pending delivery instead of using any broad
        # legacy/credential fallback for a current or ambiguous marker.
        if os.getenv(_TYPED_REGULAR_EVENT_SENDER_RUNTIME) == "1":
            typed = None
            if exact_regular_receiver_enabled and app_sender is not None:
                from firestore_server import Firestore, gallery_read_deadline
                from regular_event_runtime import configured_typed_regular_sender

                def db_for_typed_event():
                    # Called only after durable committed admission, inside the
                    # exact sender's 40s read-only non-catalog transport scope.
                    shared = gallery_read_deadline()
                    if shared is None:
                        raise ValueError("missing typed event deadline")
                    return Firestore(PROJECT, oauth_token=lambda: preview_token_supplier()(), read_deadline=shared)

                typed = configured_typed_regular_sender(None, app_sender, os.environ,
                            preview_enabled=preview_enabled, proof_db_factory=db_for_typed_event,
                            write_db_factory=db_for_downstream_outcome)
            options.pop("regular_gallery_credential", None)
            options["regular_gallery_event_sender"] = typed if typed is not None else lambda _: False
        return make_client_wsgi(supplier or adc_supplier(), "backup",
                                worker=worker if worker_enabled else None, **options)

    def client(env, start):
        # A missing ADC configuration doesn't break the staged health endpoint.
        try:
            return gateway()(env, start)
        except Exception:
            payload = b'{"status":"unavailable"}'
            start("503 Service Unavailable", [("Content-Type", "application/json"),
                  ("Cache-Control", "no-store"), ("Content-Length", str(len(payload)))])
            return [payload]

    visibility = None
    if visibility_dependencies is not None:
        from atexit import register

        visibility = open_preview_visibility(visibility_dependencies)
        if visibility is not None:
            register(visibility.close)
    @lru_cache(maxsize=1)
    def gallery_api():
        from firebase_gallery_render_guest import make_gallery_wsgi
        from firestore_server import Firestore
        return make_gallery_wsgi(Firestore("pointify-community-preview", oauth_token=supplier or adc_supplier()))

    def gallery(env, start):
        try:
            return gallery_api()(env, start)
        except Exception:
            payload = b'{"status":"unavailable"}'
            start("503 Service Unavailable", [("Content-Type", "application/json"),
                  ("Cache-Control", "no-store"), ("Content-Length", str(len(payload)))])
            return [payload]

    @lru_cache(maxsize=1)
    def preview_token_supplier():
        return supplier or adc_supplier()

    def db_for_downstream_outcome(raw):
        # Only the authenticated exact phase or owner-CAS caller reaches this.
        # The key is derived from the already-verified canonical current wire.
        from firestore_server import Firestore
        from regular_downstream_outcome import _key
        return Firestore(PROJECT, oauth_token=lambda: preview_token_supplier()(),
                         downstream_outcome_key=_key(raw), downstream_outcome_deadline=monotonic()+40)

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

        return make_github_gallery_catalog(db_for_catalog, enabled=True, backend_diagnostic=_catalog_backend_denial)

    def catalog(env, start):
        try:
            return catalog_gateway()(env, start)
        except Exception:
            try:
                _catalog_backend_denial("backend-init", "unavailable")
            except Exception:
                pass
            payload = b'{"status":"unavailable"}'
            start("503 Service Unavailable", [("Content-Type", "application/json"),
                  ("Cache-Control", "no-store"), ("Content-Length", str(len(payload)))])
            return [payload]

    @lru_cache(maxsize=1)
    def library_gateway():
        from firebase_library_exact_top import WHOLE_LIBRARY_SECONDS
        from firestore_server import Firestore, gallery_read_deadline
        from regular_gallery_github_library import make_github_gallery_library

        def db_for_library():
            shared = gallery_read_deadline()
            if shared is None:
                raise ValueError("missing library deadline")
            # Preserve the existing 40s privileged transport cap, measured
            # from the whole-library request deadline rather than each new client.
            return Firestore(
                PROJECT, oauth_token=lambda: preview_token_supplier()(),
                read_deadline=shared - (WHOLE_LIBRARY_SECONDS - 40), catalog_snapshot=True,
                catalog_read_time=True,
            )

        from firebase_library_legacy_assets import read_legacy_asset_batch

        def read_legacy_scope(db, tx, witnesses):
            # Called only after existing library authorization and current public proof.
            # Dormant migration mode must never access the existing selector config.
            approved_scope = None
            if migrate_enabled:
                try:
                    from regular_gallery_legacy_migration import approved_selectors
                    from regular_publication_mount import staged_renderer
                    if staged_renderer(os.getenv("POINTIFY_RENDER_REGULAR_PNG_CAIRO_SHA256")) is not None:
                        approved_scope = approved_selectors(os.getenv(_LEGACY_APPROVED_DESIGNS))
                except Exception:
                    # A diagnostic cannot change library availability or grant migration.
                    approved_scope = None
            return read_legacy_asset_batch(db, tx, witnesses, approved_scope=approved_scope)

        return make_github_gallery_library(db_for_library, enabled=True, backend_diagnostic=_library_backend_denial,
                                           read_legacy_asset_batch=read_legacy_scope, writer_enabled=library_writer_enabled,
                                           expert_guest_read=lambda ident: _read_installed_guest_expert(client, ident),
                                           discovery_factory=db_for_library,
                                           event_writer_actor_id="371642217" if event_writer_enabled else None)

    def library(env, start):
        try:
            return library_gateway()(env, start)
        except Exception:
            try:
                _library_backend_denial("backend-init", "unavailable")
            except Exception:
                pass
            return reply_library_unavailable(start)

    @lru_cache(maxsize=1)
    def selected_library_gateway():
        from firestore_server import Firestore, gallery_read_deadline
        from regular_gallery_selected import make_github_selected_regular

        def db_for_selected():
            # Factory is called only after existing exact owner writer auth.
            # Use the same Preview project/ADC; the non-catalog deadline scope
            # permits only read-only transactions, exact batchGet and rollback.
            shared = gallery_read_deadline()
            if shared is None:
                raise ValueError("missing selected deadline")
            return Firestore(PROJECT, oauth_token=lambda: preview_token_supplier()(), read_deadline=shared)

        return make_github_selected_regular(db_for_selected, enabled=True)

    def selected_library(env, start):
        try:
            return selected_library_gateway()(env, start)
        except Exception:
            return reply_library_unavailable(start)

    @lru_cache(maxsize=1)
    def creator_inventory_gateway():
        from firestore_server import Firestore, gallery_read_deadline
        from creator_inventory_scope import make_github_creator_regular_inventory

        def db_for_creator_inventory():
            shared = gallery_read_deadline()
            if shared is None:
                raise ValueError("missing creator inventory deadline")
            return Firestore(PROJECT, oauth_token=lambda: preview_token_supplier()(), read_deadline=shared)

        return make_github_creator_regular_inventory(db_for_creator_inventory, enabled=True,
                                                      reviewed_alias=creator_inventory_alias)

    def creator_inventory(env, start):
        try:
            return creator_inventory_gateway()(env, start)
        except Exception:
            return reply_library_unavailable(start)

    @lru_cache(maxsize=1)
    def native_owner_allocation_gateway():
        from native_owner_allocation_preflight import make_preview_native_owner_allocation
        return make_preview_native_owner_allocation(preview_token_supplier, enabled=owner_allocation_enabled,
                reviewed_alias=creator_inventory_alias, candidate_sha256=owner_candidate_sha,
                reviewed_run_sha=owner_review_sha, reviewed_run_id=owner_run_id)

    def native_owner_allocation(env, start):
        try:
            return native_owner_allocation_gateway()(env, start)
        except Exception:
            return reply_library_unavailable(start)

    if triangle_enabled:
        from time import time as _epoch
        run_id = os.getenv(_TRIANGLE_DIAGNOSTIC_RUN_ID, "")
        run_sha = os.getenv(_TRIANGLE_DIAGNOSTIC_RUN_SHA, "")
        expiry = os.getenv(_TRIANGLE_DIAGNOSTIC_EXPIRES, "")
        if (re.fullmatch(r"[1-9][0-9]{0,18}", run_id)
                and re.fullmatch(r"[a-f0-9]{40}", run_sha)
                and re.fullmatch(r"[0-9]{10}", expiry)
                and 0 < int(expiry)-_epoch() <= 900):
            from firestore_server import Firestore, gallery_read_deadline
            from regular_gallery_github_read import _FixedGithubKeys
            from triangle_masked_diagnostic import make_triangle_diagnostic

            def db_for_triangle_diagnostic():
                shared = gallery_read_deadline()
                if shared is None:
                    raise ValueError("missing exact read deadline")
                # Existing non-catalog read-only Preview project transport. Never
                # passes downstream_outcome_key or a mutation credential.
                return Firestore(PROJECT, oauth_token=lambda: preview_token_supplier()(), read_deadline=shared)
            triangle_diagnostic = make_triangle_diagnostic(
                db_for_triangle_diagnostic, _FixedGithubKeys(), enabled=True,
                reviewed_alias=creator_inventory_alias, reviewed_run_id=run_id,
                reviewed_run_sha=run_sha, expires_epoch=int(expiry))

    @lru_cache(maxsize=1)
    def current_regular_event_gateway():
        from firestore_server import Firestore, gallery_read_deadline
        from regular_event_runtime import configured_exact_regular_receiver

        def db_for_current_regular_event():
            # Called only after existing exact App writer authentication and
            # bounded public locator parsing. Same non-catalog read-only scope.
            shared = gallery_read_deadline()
            if shared is None:
                raise ValueError("missing current event deadline")
            return Firestore(PROJECT, oauth_token=lambda: preview_token_supplier()(), read_deadline=shared)

        return configured_exact_regular_receiver(db_for_current_regular_event, os.environ,
                                                 preview_enabled=preview_enabled)

    def current_regular_event(env, start):
        try:
            return current_regular_event_gateway()(env, start)
        except Exception:
            return reply_library_unavailable(start)

    @lru_cache(maxsize=1)
    def current_regular_review_gateway():
        from firestore_server import Firestore, gallery_read_deadline
        from regular_event_runtime import _enabled
        from regular_gallery_github_read import _FixedGithubKeys
        from gallery_event_review_receiver import make_current_review_receiver

        def db_for_review():
            shared = gallery_read_deadline()
            if shared is None:
                raise ValueError("missing current review deadline")
            return Firestore(PROJECT, oauth_token=lambda: preview_token_supplier()(), read_deadline=shared)

        # Separate opt-in; do not look at credentials on dormant or mismatched hosts.
        active = current_review_enabled and _enabled(os.environ, preview_enabled)
        return make_current_review_receiver(db_for_review, _FixedGithubKeys() if active else None, enabled=active,
                                            write_db_factory=db_for_downstream_outcome)

    def current_regular_review(env, start):
        try:
            return current_regular_review_gateway()(env, start)
        except Exception:
            return reply_library_unavailable(start)

    @lru_cache(maxsize=1)
    def creator_recovery_gateway():
        from firestore_server import Firestore, gallery_read_deadline
        from creator_inventory_scope import make_github_creator_regular_recovery_asset

        def db_for_creator_recovery():
            # The existing exact owner writer gate authenticates before this factory.
            shared = gallery_read_deadline()
            if shared is None:
                raise ValueError("missing creator recovery deadline")
            return Firestore(PROJECT, oauth_token=lambda: preview_token_supplier()(), read_deadline=shared)

        return make_github_creator_regular_recovery_asset(
            db_for_creator_recovery, enabled=True, reviewed_alias=creator_inventory_alias)

    def creator_recovery_asset(env, start):
        try:
            return creator_recovery_gateway()(env, start)
        except Exception:
            return reply_library_unavailable(start)

    def reply_library_unavailable(start):
        from regular_gallery_github_read import _reply
        return _reply(start, "503 Service Unavailable", {"status": "unavailable"})

    @lru_cache(maxsize=1)
    def legacy_migration_gateway():
        from firestore_server import Firestore
        from regular_gallery_legacy_migration import make_legacy_migration

        def writer():
            return Firestore(PROJECT, oauth_token=lambda: preview_token_supplier()())

        return make_legacy_migration(
            writer, os.getenv(_LEGACY_APPROVED_DESIGNS), os.getenv("POINTIFY_RENDER_REGULAR_PNG_CAIRO_SHA256"),
            enabled=True,
        )

    def legacy_migration(env, start):
        try:
            return legacy_migration_gateway()(env, start)
        except Exception:
            return reply_library_unavailable(start)

    @lru_cache(maxsize=1)
    def owner_repair_gateway():
        from firebase_library_legacy_review import make_manual_owner_repair
        from firebase_library_source_snapshot import SECONDS
        from firestore_server import Firestore, gallery_read_deadline

        def read_factory():
            shared = gallery_read_deadline()
            if shared is None:
                raise ValueError("missing library deadline")
            return Firestore(PROJECT, oauth_token=lambda: preview_token_supplier()(),
                             read_deadline=shared - (SECONDS - 40), catalog_snapshot=True)

        def writer_factory():
            return Firestore(PROJECT, oauth_token=lambda: preview_token_supplier()())

        return make_manual_owner_repair(read_factory, writer_factory, os.getenv(_LEGACY_APPROVED_DESIGNS),
                                        os.getenv("POINTIFY_RENDER_REGULAR_PNG_CAIRO_SHA256"),
                                        os.getenv(_OWNER_REPAIR_WORKFLOW_SHA), enabled=True)

    def owner_repair(env, start):
        try:
            return owner_repair_gateway()(env, start)
        except Exception:
            return reply_library_unavailable(start)

    creator_guest = None
    creator_guest_runtime = (os.getenv(_CREATOR_GUEST_RUNTIME) == "1"
                             and all(os.environ.get(key) == value for key, value in _PREVIEW_RENDER.items()))
    if preview_enabled and (creator_guest_configured is True or creator_guest_runtime):
        from firestore_server import Firestore
        from creator_portfolio_guest import make_creator_guest_wsgi
        portfolio_db_factory = None
        if creator_guest_runtime and os.getenv(_CREATOR_PINNED_PORTFOLIO) == "1":
            portfolio_db_factory = lambda alias, deadline: Firestore(
                PROJECT, oauth_token=lambda: preview_token_supplier()(), read_deadline=deadline,
                catalog_read_time=True, creator_guest_alias=alias)
        creator_guest = make_creator_guest_wsgi(
            lambda: Firestore(PROJECT, oauth_token=lambda: preview_token_supplier()()),
            enable_source_alias=(creator_guest_runtime and os.getenv(_EXPERT_CREATOR_SOURCE_ALIAS) == "1"),
            portfolio_db_factory=portfolio_db_factory,
            enable_regular_share=(preview_enabled is True and creator_guest_runtime
                                  and os.getenv(_EXPERT_CREATOR_SOURCE_ALIAS) == "1"
                                  and os.getenv(_REGULAR_CREATOR_SHARE) == "1"),
        )

    app = create_render_wsgi(worker, client if preview_enabled else None,
            check_worker_bearer=trusted_worker_bearer if worker_enabled else None, native_visibility=visibility,
            gallery=gallery if preview_enabled and os.getenv("POINTIFY_GALLERY_DOWNLOADS_ENABLED") == "1" else None,
            regular_proof=regular_proof if preview_enabled else None,
            catalog_snapshot=catalog if catalog_enabled else None,
            library_snapshot=library if library_enabled else None,
            selected_library=selected_library if selected_library_enabled else None,
            creator_guest=creator_guest,
            creator_regular_inventory=creator_inventory if creator_inventory_enabled else None,
            native_owner_allocation=native_owner_allocation if owner_allocation_enabled else None,
            triangle_diagnostic=triangle_diagnostic,
            current_regular_event=current_regular_event if exact_regular_receiver_enabled else None,
            current_regular_review=current_regular_review if current_review_enabled else None,
            creator_regular_recovery_asset=creator_recovery_asset if creator_recovery_enabled else None,
            legacy_migration=legacy_migration if migrate_enabled else None,
            legacy_owner_repair=owner_repair if owner_repair_enabled else None)
    # An app inherited from the arbiter retains the arbiter's PID.
    app.pointify_app_created_pid = os.getpid()
    return app


def open_preview_visibility(deps):
    """Single guarded composition path for the optional post-fork mount."""
    from preview_visibility_host import PreviewVisibilityDependencies, compose_preview_visibility
    from preview_visibility_jvm import start_worker_runtime

    if type(deps) is PreviewVisibilityDependencies and deps.enabled is True and start_worker_runtime(
            worker_pid=deps.worker_pid, single_worker=deps.single_worker, preload=deps.preload):
        return compose_preview_visibility(deps)
    return None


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
