"""Synthetic read-only proof for the Expert-first creator alias; never connects to Firebase."""
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import prepare_creator_github_review_bundle as target
from firebase_gallery_catalog import Unavailable
from firestore_server import Timestamp

ALIAS = "a" * 32
EXPERT = "b" * 64
UID = "test-owner"
GENERATION = 1_767_225_600_000  # 2026-01-01T00:00:00Z
AT = "2026-12-19T20:10:00Z"
CUTOVER = "2026-12-19T20:00:00Z"


class MemoryFirestore:
    prefix = target.PREFIX

    def __init__(self, *, hidden=False, stale=False, no_explicit_time=False, mixed=False):
        self.expert = {"status": "published", "publicationVisibility": "hidden" if hidden else "visible",
                       "publishedAt": Timestamp(AT)}
        self.vector = ({"ownerUid": UID, "slot": "1", "status": "published",
                        "publishedAt": Timestamp(AT), "title": "Pointer 1"} if mixed else None)
        self.documents = {
            ("config", "community"): {"enabled": True, "publicReadEnabled": True},
            ("publicCreatorIndexBindings", ALIAS): {
                "schema": 1, "uid": UID, "generation": GENERATION,
                "vectorMarker": False, "ownerMarker": False, "items": [],
            },
            ("communityAccountErasureAccountGenerations", UID): {"createdAtMs": GENERATION + stale},
            ("profiles", UID): {"handle": "pixel_otter_0001", "displayName": "pixel_otter_0001"},
            ("expertV2PublicMedia", EXPERT): {} if no_explicit_time else self.expert,
        }
        if self.vector:
            self.documents[("designs", UID + "_1")] = self.vector

    def read(self, tx, *paths, **options):
        assert tx == "fixture"
        return [SimpleNamespace(fields=self.documents[path]) if path in self.documents else None
                for path in paths]

    def transact(self, operation, *, read_only):
        assert read_only is True
        result, writes = operation("fixture")
        assert writes == []
        return result


def prepare(db, *, allowed=True, wrong_owner=False, enrolled_at=AT, previous=None):
    from plan_creator_github_files import _expert_bindings

    permit = {"schema": 1, "alias": ALIAS, "uid": UID,
              "generation": GENERATION, "enrolledAt": enrolled_at}
    vectors = [{"kind": "vector", "sourceId": UID + "_1", "publishedAt": AT}] if db.vector else []
    with (patch.object(target, "_vector_bindings", return_value=vectors),
          patch.object(target, "_visible", return_value=True),
          patch("plan_creator_github_files._owner_expert_docs",
                return_value=[(EXPERT, db.expert, AT)]),
          patch("plan_creator_github_files.resolve_expert_owner",
                return_value="different-owner" if wrong_owner else UID),
          patch.object(target, "_expert_bindings", wraps=_expert_bindings),
          patch.object(target, "package_selected_profile", return_value=b"synthetic profile"),
          patch.object(target, "preview_png", return_value=b"synthetic image"),
          patch.object(target, "cursor_caption", side_effect=lambda kind, _: kind.capitalize())):
        return target.prepare_creator_github_bundle(
            db, reviewed_permit=permit, deployed_cutover=CUTOVER, previous=previous,
            allow_expert_enrollment=allowed,
        )


class ExpertEnrollmentTest(unittest.TestCase):
    def test_first_expert_and_later_vector_use_same_existing_alias(self):
        expert = prepare(MemoryFirestore())
        path = f"docs/community-creator-previews/{ALIAS}/README.md"
        self.assertIn("@pixel_otter_0001", expert.public_files[path])
        self.assertIn("No public cursors in this section.", expert.public_files[path])
        self.assertIn("### [Expert]", expert.public_files[path])
        self.assertEqual(1, len(expert.manifest["stems"]))
        mixed = prepare(MemoryFirestore(mixed=True), previous=expert.manifest)
        self.assertEqual(ALIAS, mixed.manifest["alias"])
        self.assertIn("### [Pointer 1]", mixed.public_files[path])
        self.assertIn("### [Expert]", mixed.public_files[path])
        self.assertEqual(2, len(mixed.manifest["stems"]))
        self.assertTrue(set(expert.manifest["stems"]).issubset(mixed.manifest["stems"]))
        self.assertNotIn(UID, mixed.public_files[path])

    def test_denies_disabled_hidden_wrong_owner_stale_and_unproven_timestamp(self):
        cases = (
            (MemoryFirestore(), {"allowed": False}),
            (MemoryFirestore(hidden=True), {}),
            (MemoryFirestore(), {"wrong_owner": True}),
            (MemoryFirestore(stale=True), {}),
            (MemoryFirestore(no_explicit_time=True), {}),
            (MemoryFirestore(), {"enrolled_at": "2026-12-19T19:59:59Z"}),
            (MemoryFirestore(), {"enrolled_at": "2026-12-19T20:05:00Z"}),
        )
        for db, opts in cases:
            with self.subTest(options=opts), self.assertRaises(Unavailable):
                prepare(db, **opts)


if __name__ == "__main__":
    unittest.main()
