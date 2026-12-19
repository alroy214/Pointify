"""Synthetic ready/version fixtures for the wait-only workflow handoff."""
from hashlib import sha256
import unittest

from authorize_gallery_operation import PREFIX, authorize_current_ready_operation
from firestore_server import Document, Timestamp
from wait_gallery_operation import NAME, wait_then_authorize

OP = "1" * 64
SCOPE = "2" * 64
MEDIA = "3" * 64
DIGEST = "4" * 64
UID = "FixtureCreator"


def ready_firestore(state="ready"):
    return {"name": NAME + OP, "fields": {
        "schema": {"integerValue": "1"}, "operationId": {"stringValue": OP},
        "action": {"stringValue": "hide"}, "generation": {"stringValue": SCOPE},
        "state": {"stringValue": state},
        "readyRevision": {"stringValue": "3"} if state == "ready" else {"nullValue": None},
    }}


class Snapshot:
    prefix = PREFIX

    def __init__(self):
        scope = {"schema": 1, "operationId": OP, "generation": SCOPE, "readyRevision": "3"}
        self.rows = {
            ("communityGalleryOperations", OP): Document("version-1", scope | {"action": "hide", "state": "ready"}),
            ("communityGalleryOperationAuthority", OP): Document("version-1", scope | {
                "action": "hide", "ownerUid": UID, "authGeneration": 1, "publicationId": MEDIA, "digest": DIGEST,
            }),
            ("communityGalleryMutationCurrent", MEDIA): Document("version-1", scope),
            ("communityAccountErasureAccountGenerations", UID): Document("generation",
                                                                          {"createdAtMs": 1}),
            ("config", "community"): Document("config-1", {"enabled": True, "publicReadEnabled": True}),
            ("config", "expertRecipeQueue"): Document("config-2", {"enabled": True}),
            ("expertV2PublicMedia", MEDIA): Document("version-1", {
                "ownerKey": sha256(UID.encode()).hexdigest(), "sha256": DIGEST, "status": "published",
                "mime": "image/png", "publishedAt": Timestamp("2026-12-19T00:00:00Z"), "publicationVisibility": "hidden",
            }),
        }

    def read(self, tx, *paths, **options):
        assert tx == "snapshot" and options["require_complete"] is True
        assert "payload" not in options.get("mask", ())
        return [self.rows.get(path) for path in paths]

    def transact(self, callback, *, read_only=False):
        assert read_only
        accepted, writes = callback("snapshot")
        assert writes == []
        return accepted

    def authorize(self, operation):
        return authorize_current_ready_operation(self, opaque_operation=operation)


class HandoffTest(unittest.TestCase):
    def test_ready_then_exact_authority_only(self):
        snapshot = Snapshot()
        self.assertTrue(wait_then_authorize(OP, lambda *_: ready_firestore(), snapshot.authorize))

    def test_ready_alone_never_produces_bypass_for_changed_source_or_superseded_pointer(self):
        snapshot = Snapshot()
        source = ("expertV2PublicMedia", MEDIA)
        pointer = ("communityGalleryMutationCurrent", MEDIA)
        initial_source = snapshot.rows[source]
        snapshot.rows[source] = Document("version-after-ready", initial_source.fields)
        self.assertFalse(wait_then_authorize(OP, lambda *_: ready_firestore(), snapshot.authorize))
        snapshot.rows[source] = initial_source
        snapshot.rows[pointer] = Document("version-1", snapshot.rows[pointer].fields | {"operationId": "6" * 64})
        self.assertFalse(wait_then_authorize(OP, lambda *_: ready_firestore(), snapshot.authorize))

    def test_superseded_wait_does_not_authorize(self):
        def never(_):
            self.fail("Exact authority should not be queried for a superseded receipt")
        self.assertFalse(wait_then_authorize(OP, lambda *_: ready_firestore("superseded"), never))


if __name__ == "__main__":
    unittest.main()
