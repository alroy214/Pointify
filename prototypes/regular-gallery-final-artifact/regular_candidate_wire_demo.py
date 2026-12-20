"""Connect the exact #414 candidate writes accepted by the #419 demo Rules.

The source is one authenticated, synthetic fixture marker, not trusted live data.
This attachment is default-off and uses only the fixed #424 loopback transport.
"""
from hashlib import sha256

from firebase_gallery_vector import Unavailable
from firestore_server import Timestamp
from regular_commit_prepare import (
    ReadEvidence, TrustedRegularWork, prepare_first_create, render_candidate,
)
from regular_final_contract import RegularFinalSnapshot, _hex, select_saved_regular_png
from regular_firestore_wire_demo import _Loopback, _paths, _versioned

UID = "synthetic_owner"
DESIGN = UID + "_1"
CLIENT_NONCE = "b" * 64


def _opaque(domain, *parts):
    return sha256("\n".join((domain, *parts)).encode("ascii")).hexdigest()


def _observe(db, tx):
    head, receipt, marker, generation, hidden, erased = db.read(
        tx, ("regularGalleryHeads", DESIGN), ("regularGalleryOperations", CLIENT_NONCE),
        ("designs", DESIGN), ("communityAccountErasureAccountGenerations", UID),
        ("fixtureHidden", UID), ("fixtureErasure", UID), require_complete=True,
    )
    if any(row is None for row in (head, receipt, marker, generation)) or hidden or erased:
        raise Unavailable()
    stamps = head.fields.get("committedAt")
    shared = {"schema": 1, "operationId": CLIENT_NONCE, "committedAt": stamps}
    data = marker.fields
    account_generation = generation.fields.get("createdAtMs")
    if (type(stamps) is not Timestamp or type(head.fields.get("schema")) is not int
            or type(receipt.fields.get("schema")) is not int
            or head.fields != shared or receipt.fields != shared | {"designId": DESIGN, "action": "publish"}
            or not head.version == receipt.version == marker.version
            or data.get("ownerUid") != UID or data.get("slot") != "1" or data.get("status") != "published"
            or data.get("updatedAt") != stamps or data.get("publishedAt") != stamps
            or type(account_generation) is not int or account_generation <= 0):
        raise Unavailable()
    publication = _opaque("regular-demo-verified-publication-v1", DESIGN)
    incarnation = _opaque("regular-demo-verified-incarnation-v1", DESIGN, str(account_generation), marker.version)
    final_id = _opaque("regular-demo-server-final-v1", incarnation, CLIENT_NONCE)
    if final_id == CLIENT_NONCE or not _hex(final_id):
        raise Unavailable()
    work = TrustedRegularWork(final_id, publication, incarnation, account_generation)
    paths = _paths(final_id, publication)
    final, pointer, sidecar = db.read(tx, paths.final, paths.pointer, paths.sidecar, require_complete=True)
    current = ReadEvidence(work, _versioned(marker), True, True,
                           _versioned(final), _versioned(pointer), _versioned(sidecar))
    return current, paths


def finalize_verified_fixture_candidate(*, render_png, debug_enabled=False):
    db = _Loopback(debug_enabled)
    first, _ = db.transact(lambda tx: (_observe(db, tx), []), read_only=True)
    candidate = render_candidate(first, render_png=render_png, enabled=True)

    def commit(tx):
        current, paths = _observe(db, tx)
        proposal = prepare_first_create(candidate, current, enabled=True)
        if proposal is None:
            return False, []
        return True, [db.write(path, data, exists=False) for path, data in (
            (paths.final, proposal.final), (paths.pointer, proposal.pointer), (paths.sidecar, proposal.sidecar),
        )]

    return db.transact(commit)


def read_verified_fixture_png(*, debug_enabled=False):
    db = _Loopback(debug_enabled)

    def read(tx):
        current, _ = _observe(db, tx)
        work = current.work
        snapshot = RegularFinalSnapshot(
            current.source, work.publication_key, work.incarnation, work.auth_generation,
            current.owner_visible, current.erasure_clear, current.final, current.pointer, current.sidecar,
        )
        return select_saved_regular_png(snapshot, expected_operation=work.operation, enabled=True), []

    return db.transact(read, read_only=True)
