"""Optional source composition for the existing single, non-preloaded Preview worker."""
from dataclasses import dataclass
import os
from threading import Event, Thread
from time import time
from typing import Callable

from account_visibility_transport import PROJECT, ROUTE
from preview_google_keystore_provider import google_keystore_provider
from preview_google_keystore_status import GoogleKeystoreStatusCache
from preview_native_visibility_function import PreviewNativeVisibilityFunction, _right_transport
from preview_visibility_firebase_admin import preview_revoked_firebase_verifier
from preview_visibility_firebase_rest import preview_rest_firebase_verifier
from preview_visibility_native_ingress import CHALLENGE_ROUTE, ISSUE_ROUTE, PreviewVisibilityNativeIngress

VISIBILITY_PATHS = frozenset((ROUTE, CHALLENGE_ROUTE, ISSUE_ROUTE))


@dataclass(frozen=True, slots=True)
class PreviewVisibilityDependencies:
    # Explicitly reviewed dependencies of the post-fork worker. No environment-based
    # automatic activation, synthetic options, or substitutions for these checks.
    db: object
    approved_signing_digests: tuple
    approved_version_codes: tuple
    firebase_admin_app: object
    trusted_https: Callable
    admit_proof: Callable
    prove_attribution: Callable
    prove_receipt_storage_ready: Callable
    worker_pid: int
    single_worker: bool
    preload: bool
    enabled: bool = False
    firebase_lookup_authority: object = None


class _StatusRefresh:
    def __init__(self, cache):
        self._cache = cache
        self._stop = Event()
        self._thread = Thread(name="pointify-preview-attestation-status", target=self._run, daemon=True)

    def start(self):
        self._thread.start()

    def _run(self):
        while not self._stop.is_set():
            self._cache.refresh()
            if self._stop.wait(self._cache.next_refresh_in()):
                return

    def close(self):
        self._stop.set()


def compose_preview_visibility(deps=None):
    """Return optional worker-local WSGI or None; never start a JVM or trust a fallback."""
    if (type(deps) is not PreviewVisibilityDependencies or deps.enabled is not True
            or deps.single_worker is not True or deps.preload is not False
            or type(deps.worker_pid) is not int or deps.worker_pid != os.getpid()
            or os.environ.get("GOOGLE_CLOUD_PROJECT") != PROJECT
            or not _right_transport(deps.db, False)
            or not all(callable(check) for check in (deps.trusted_https,
                                                    deps.admit_proof, deps.prove_attribution,
                                                    deps.prove_receipt_storage_ready))):
        return None

    # No configuration means no thread and no outbound connection at all.
    if deps.firebase_lookup_authority is None:
        verify_firebase = preview_revoked_firebase_verifier(deps.firebase_admin_app, enabled=True)
    elif deps.firebase_admin_app is None:
        verify_firebase = preview_rest_firebase_verifier(deps.firebase_lookup_authority, enabled=True)
    else:
        return None  # Never ambiguously choose between two trust sources.
    if verify_firebase is None:
        return None
    cache = GoogleKeystoreStatusCache(enabled=True)
    provider = google_keystore_provider(enabled=True, approved_signing_digests=deps.approved_signing_digests,
                                        approved_version_codes=deps.approved_version_codes,
                                        authenticated_google_status=cache)
    if provider is None:
        return None

    def receipt_storage_ready(db):
        # Require both actual storage policy proof and fresh Google state on every
        # handshake/issued ticket use; no verifying or accepting during refresh.
        return cache() is not None and deps.prove_receipt_storage_ready(db) is True

    service = PreviewNativeVisibilityFunction(
        deps.db, enabled=True, demo=False, verify_firebase_revoked_checked=verify_firebase,
        verify_registered_app=provider, registered_cert_sha256=deps.approved_signing_digests[0],
        clock=lambda:int(time()), admit_proof=deps.admit_proof, prove_attribution=deps.prove_attribution,
        prove_receipt_storage_ready=receipt_storage_ready,
    )
    ingress = PreviewVisibilityNativeIngress(service, enabled=True, trusted_https=deps.trusted_https)
    worker = _StatusRefresh(cache)
    worker.start()

    def app(env, start):
        # Do not reuse inherited sockets/cache if scope is accidentally forked.
        if os.getpid() != deps.worker_pid:
            return PreviewVisibilityNativeIngress()(env, start)
        return ingress(env, start)
    app.close = worker.close
    return app
