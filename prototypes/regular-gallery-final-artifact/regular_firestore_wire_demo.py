"""Loopback-only Firestore bridge for synthetic Regular gallery fixtures.

This module deliberately has no production constructor, auth, Rules, or route.
Sources, work and fences in this namespace are seeded only by the demo test.
"""
from dataclasses import dataclass
import json
import os
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

from firebase_gallery_vector import Unavailable
from firestore_server import Firestore, FirestoreError
from regular_commit_prepare import ReadEvidence, TrustedRegularWork, prepare_first_create, render_candidate
from regular_final_contract import RegularFinalSnapshot, Versioned, _hex, select_saved_regular_png

PROJECT = "demo-pointify-regular-wire"
HOST = "127.0.0.1:8262"
PREFIX = f"projects/{PROJECT}/databases/(default)/documents"
URL = f"http://{HOST}/v1/{PREFIX}"
SUFFIXES = {":beginTransaction", ":batchGet", ":commit", ":rollback"}


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class _Loopback(Firestore):
    def __init__(self, debug_enabled):
        if (debug_enabled is not True or os.environ.get("FIRESTORE_EMULATOR_HOST") != HOST
                or os.environ.get("GCLOUD_PROJECT") != PROJECT):
            raise Unavailable()
        super().__init__(PROJECT, emulator=True)
        self._only_local = build_opener(ProxyHandler({}), _NoRedirect()).open

    def request(self, method, suffix, body=None):
        if self.url != URL or self.prefix != PREFIX or method != "POST" or suffix not in SUFFIXES:
            raise Unavailable()
        request = Request(URL + suffix, method="POST", data=json.dumps(body, allow_nan=False).encode(),
                          headers={"Authorization": "Bearer owner", "Content-Type": "application/json"})
        try:
            with self._only_local(request, timeout=8) as response:
                return json.loads(response.read(4_000_000))
        except HTTPError as error:
            try:
                code = json.loads(error.read(8192)).get("error", {}).get("status", str(error.code))
            except (ValueError, AttributeError):
                code = str(error.code)
            raise FirestoreError(code) from None


@dataclass(frozen=True)
class _Paths:
    work: tuple
    source: tuple
    fence: tuple
    final: tuple
    pointer: tuple
    sidecar: tuple


def _paths(operation, publication):
    if not _hex(operation) or not _hex(publication):
        raise Unavailable()
    return _Paths(
        ("regularWireDemoWork", operation), ("regularWireDemoSource", publication),
        ("regularWireDemoFence", publication), ("regularWireDemoFinal", operation),
        ("regularWireDemoPointer", publication), ("regularWireDemoPng", operation),
    )


def _versioned(doc):
    return None if doc is None else Versioned(doc.fields, doc.version)


def _read_current(db, transaction, paths, operation, publication):
    if not transaction:
        raise Unavailable()
    work, source, fence, final, pointer, sidecar = db.read(
        transaction, paths.work, paths.source, paths.fence, paths.final, paths.pointer,
        paths.sidecar, require_complete=True,
    )
    if work is None or source is None or fence is None:
        raise Unavailable()
    if (set(work.fields) != {"publicationKey", "incarnation", "authGeneration"}
            or set(fence.fields) != {"incarnation", "authGeneration", "ownerVisible", "erasureClear"}
            or work.fields["publicationKey"] != publication
            or work.fields["incarnation"] != fence.fields["incarnation"]
            or type(work.fields["authGeneration"]) is not int
            or type(fence.fields["authGeneration"]) is not int
            or work.fields["authGeneration"] != fence.fields["authGeneration"]):
        raise Unavailable()
    return ReadEvidence(
        TrustedRegularWork(operation, publication, fence.fields["incarnation"], fence.fields["authGeneration"]),
        _versioned(source), fence.fields["ownerVisible"], fence.fields["erasureClear"],
        _versioned(final), _versioned(pointer), _versioned(sidecar),
    )


def finalize_first_publication(*, operation, publication, render_png, debug_enabled=False):
    """Run isolated two snapshots plus an atomic three-create commit; never expose a staged pointer."""
    db = _Loopback(debug_enabled)
    paths = _paths(operation, publication)
    first = db.transact(
        lambda tx: (_read_current(db, tx, paths, operation, publication), []), read_only=True,
    )
    # The callback models the already reviewed renderer; this harness never calls a service.
    candidate = render_candidate(first, render_png=render_png, enabled=True)

    def finish(tx):
        current = _read_current(db, tx, paths, operation, publication)
        proposal = prepare_first_create(candidate, current, enabled=True)
        if proposal is None:
            return False, []
        return True, [db.write(path, payload, exists=False) for path, payload in (
            (paths.final, proposal.final), (paths.pointer, proposal.pointer), (paths.sidecar, proposal.sidecar),
        )]

    return db.transact(finish)


def read_committed_regular_png(*, operation, publication, debug_enabled=False):
    """Verify actual server commit metadata and return only persisted bytes."""
    db = _Loopback(debug_enabled)
    paths = _paths(operation, publication)

    def inspect(tx):
        current = _read_current(db, tx, paths, operation, publication)
        w = current.work
        snapshot = RegularFinalSnapshot(
            current.source, publication, w.incarnation, w.auth_generation,
            current.owner_visible, current.erasure_clear, current.final, current.pointer, current.sidecar,
        )
        return select_saved_regular_png(snapshot, expected_operation=operation, enabled=True), []

    return db.transact(inspect, read_only=True)
