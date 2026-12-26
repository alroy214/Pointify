"""Synthetic contract fixtures; no network, emulator account, or data writes."""
from dataclasses import replace
from datetime import datetime, timezone
from hashlib import sha256
import unittest

from expert_same_record_update import UpdateBinding, plan_same_record, recipe_digest
from firestore_server import Timestamp
from publication_gateway import Conflict, Unavailable
from test_validate_recipe import sample


UID = "synthetic-owner"
OWNER = sha256(UID.encode()).hexdigest()
SLOT_TIME = "2026-01-01T00:00:00Z"
JOB = sha256(f"3:{SLOT_TIME}".encode()).hexdigest()
PUBLICATION = sha256(f"{OWNER}-{JOB}".encode()).hexdigest()
GENERATION = 1767000000000
NOW = datetime(2026, 1, 1, 0, 10, tzinfo=timezone.utc)


def image(payload):
    return {"payload": payload, "sha256": sha256(payload).hexdigest(),
            "mime": "image/gif", "hotspotX": 0.0, "hotspotY": 0.5}


def fixture(visibility="hidden"):
    before, after = image(b"synthetic old image"), image(b"synthetic new image")
    recipe = sample()
    binding = UpdateBinding(3, SLOT_TIME, JOB, PUBLICATION, GENERATION, 0, before["sha256"],
                            "a" * 64, recipe_digest(recipe))
    trusted = {"owner": OWNER, "status": "published", "publicationId": PUBLICATION,
               "reviewSha256": before["sha256"], "digest": "b" * 64, "generation": 2}
    review = before | {"ownerUid": UID, "createdAt": Timestamp("2026-01-01T00:01:00Z")}
    public = before | {"ownerKey": OWNER, "status": "published", "publicationVisibility": visibility,
                       "publicCreatorHandle": "@test", "publicCreditGeneration": GENERATION,
                       "emojiCount": 19, "publishedAt": Timestamp("2026-01-01T00:02:00Z")}
    stage = {"commitment": binding.commitment(UID), "recipe": recipe,
             "review": after | {"ownerUid": UID, "createdAt": Timestamp("2026-01-01T00:09:00Z")}}
    return binding, dict(current_generation=GENERATION, trusted=trusted, current_review=review,
                         public=public, stage=stage, receipt=None, now=NOW)


class SameRecordUpdateTest(unittest.TestCase):
    def test_hidden_and_visible_preserve_all_unrelated_fields(self):
        for visibility in ("hidden", "visible"):
            with self.subTest(visibility=visibility):
                binding, args = fixture(visibility)
                plan = plan_same_record(UID, binding, **args)
                old_public = args["public"]
                current_public = old_public | plan.public_patch
                self.assertEqual(plan.visibility, visibility)
                self.assertEqual(set(plan.public_patch), {"payload", "sha256", "mime", "hotspotX", "hotspotY"})
                for key in ("publicationVisibility", "ownerKey", "status", "publicCreatorHandle",
                            "publicCreditGeneration", "emojiCount", "publishedAt"):
                    self.assertEqual(current_public[key], old_public[key])
                current_trusted = args["trusted"] | plan.trusted_patch
                self.assertEqual(current_trusted["publicationId"], PUBLICATION)
                self.assertEqual(current_trusted["digest"], args["trusted"]["digest"])
                self.assertEqual(current_trusted["generation"], 2)
                self.assertEqual(current_trusted["reviewSha256"], current_public["sha256"])
                self.assertEqual(plan.receipt["revision"], 1)
                self.assertEqual(args["current_review"] | plan.private_patch,
                                 plan.public_patch | {"ownerUid": UID, "createdAt": args["current_review"]["createdAt"]})
                self.assertEqual(old_public["sha256"], binding.prior_sha256)

    def test_exact_retry_readback_no_second_patch(self):
        binding, args = fixture()
        plan = plan_same_record(UID, binding, **args)
        args.update(trusted=args["trusted"] | plan.trusted_patch,
                    public=args["public"] | plan.public_patch,
                    current_review=args["current_review"] | plan.private_patch,
                    receipt=plan.receipt, stage=None)
        self.assertIsNone(plan_same_record(UID, binding, **args))
        with self.assertRaises(Conflict):
            plan_same_record(UID, replace(binding, request_id="c" * 64), **args)
        args["trusted"]["publicationRevision"] = 2
        with self.assertRaises(Conflict):
            plan_same_record(UID, binding, **args)

    def test_wrong_owner_slot_publication_prior_and_generation(self):
        for change in ({"slot": 4}, {"slot_created_at": "2026-01-01T00:02:00Z"},
                       {"job": "d" * 64}, {"publication": "d" * 64}, {"prior_revision": 1},
                       {"prior_sha256": "d" * 64}, {"owner_generation": GENERATION + 1}):
            binding, args = fixture()
            with self.subTest(change=change), self.assertRaises(Conflict):
                plan_same_record(UID, replace(binding, **change), **args)
        binding, args = fixture()
        with self.assertRaises(Conflict):
            plan_same_record("other-owner", binding, **args)

    def test_missing_withdrawn_wrong_private_review_and_stale_stage(self):
        for target, change in (("trusted", {"publicationWithdrawn": True}),
                               ("public", {"status": "withdrawn"}),
                               ("public", {"publicationVisibility": "unknown"}),
                               ("current_review", {"ownerUid": "other-owner"}),
                               ("stage", {"commitment": "d" * 64}),
                               ("stage", {"recipe": sample(seed=4)})):
            binding, args = fixture()
            args[target].update(change)
            with self.subTest(target=target, change=change), self.assertRaises(Conflict):
                plan_same_record(UID, binding, **args)
        for target in ("trusted", "public", "current_review", "stage"):
            binding, args = fixture()
            args[target] = None
            with self.subTest(target=target), self.assertRaises(Conflict):
                plan_same_record(UID, binding, **args)
        binding, args = fixture()
        args["stage"]["review"]["createdAt"] = Timestamp("2025-12-31T23:00:00Z")
        with self.assertRaises(Unavailable):
            plan_same_record(UID, binding, **args)
        binding, args = fixture()
        args["stage"]["review"]["payload"] = b"incorrect digest"
        with self.assertRaises(Unavailable):
            plan_same_record(UID, binding, **args)
