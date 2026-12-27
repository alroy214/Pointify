"""Offline proof for typed current-only planning. No real account or network."""
from base64 import b64encode
from copy import deepcopy
from hashlib import sha256
from pathlib import Path
from unittest import TestCase
from unittest.mock import patch, Mock

import plan_typed_regular_gallery_event as plan


class TypedEventPlanTest(TestCase):
    def setUp(self):
        alias, public = "a" * 32, "b" * 32
        self.png, self.profile = b"synthetic-png", b"synthetic-profile"
        png_digest, profile_digest = sha256(self.png).hexdigest(), sha256(self.profile).hexdigest()
        self.meta = {"kind": "vector", "stem": "cursor-" + "c" * 64, "title": "Mint Arrow",
                     "namePolicy": "regular-color-shape-v1", "creatorAlias": alias,
                     "creatorName": "@lunar_otter_1234", "publicationId": public,
                     "publishedAt": "2026-12-01T00:00:00.000000000Z"}
        event = {"schema": 2, "kind": "regular", "revision": 1, "visibility": "current", "fence": "d" * 64,
                 "wake": plan._hash({"domain": "pointify-public-regular-event-v2", "creatorAlias": alias,
                                      "publicationId": public}),
                 "commitment": plan._hash({"domain": "pointify-gallery-content-v2", "kind": "regular",
                                           "png": png_digest, "recipeOrProfile": profile_digest,
                                           "publicMetadata": plan._hash(self.meta)})}
        self.wire = {"creatorAlias": alias, "publicationId": public, "event": event}
        self.raw = plan._json(self.wire).decode("ascii")
        self.response = {"schema": 2, "kind": "current-regular-event", "locator": event["wake"],
                         "event": event, "metadata": self.meta, "pngSha256": png_digest,
                         "profileSha256": profile_digest, "pngBase64": b64encode(self.png).decode("ascii"),
                         "profileBase64": b64encode(self.profile).decode("ascii")}
        self.receipt = plan.validate_receipt(self.raw, self.response)
        self.baseline = ({}, {}, '{"schema":1,"release":1,"assets":[]}', 1, {})

    def test_read_receipt_preserves_authenticated_exact_schema_and_no_retry(self):
        token = 'valid.fixture.token'
        with patch.object(plan, 'post_current_receipt_raw', return_value=plan._json(self.response)) as post:
            self.assertEqual(plan._read_receipt(self.raw, token), self.receipt)
            post.assert_called_once_with(token, self.raw.encode('ascii'))
        wrong = deepcopy(self.response)
        wrong['metadata']['creatorName'] = '@mint_fox_9999'
        with patch.object(plan, 'post_current_receipt_raw', return_value=plan._json(wrong)) as post:
            with self.assertRaises(plan.Unavailable):
                plan._read_receipt(self.raw, token)
            post.assert_called_once()
        with patch.object(plan, 'post_current_receipt_raw', side_effect=ValueError('framing')) as post:
            with self.assertRaises(ValueError):
                plan._read_receipt(self.raw, token)
            post.assert_called_once()

    def test_verified_exact_pair_no_mutation(self):
        source, baseline = Mock(return_value=self.receipt), Mock(return_value=self.baseline)
        result = plan.plan_current_create(self.raw, source, baseline)
        self.assertEqual(result.stem, self.meta["stem"])
        self.assertEqual(result.receipt[1:], (self.png, self.profile))
        self.assertEqual(source.call_count, 3)
        self.assertEqual(baseline.call_count, 2)
        self.assertNotIn("synthetic", repr(result))

    def test_malformed_stale_and_retired_rejected(self):
        for field, value in (("schema", True), ("kind", "expert"), ("visibility", "retired"),
                             ("revision", 0), ("fence", "bad"), ("wake", "0" * 64)):
            wire = deepcopy(self.wire)
            wire["event"][field] = value
            with self.subTest(field=field), self.assertRaises(plan.Unavailable):
                plan.decode_typed_event(plan._json(wire).decode("ascii"))
        with self.assertRaises(plan.Unavailable):
            plan.decode_typed_event(self.raw + " ")

    def test_mismatched_metadata_and_payload_rejected(self):
        for fields in ({"locator": "0" * 64}, {"profileSha256": "0" * 64},
                       {"metadata": self.meta | {"title": "Arbitrary user label"}},
                       {"metadata": self.meta | {"title": "Blue Arrow"}},
                       {"metadata": self.meta | {"creatorName": "different_creator"}},
                       {"metadata": self.meta | {"ownerUid": "private"}},
                       {"event": self.wire["event"] | {"revision": 2}},
                       {"pngBase64": b64encode(b"different").decode("ascii")}):
            with self.subTest(fields=tuple(fields)), self.assertRaises(plan.Unavailable):
                plan.validate_receipt(self.raw, self.response | fields)

    def test_conflict_or_drift_never_plans(self):
        stem = self.meta["stem"]
        for baseline in (({stem: "page"}, *self.baseline[1:]),
                         ({}, {"creator": stem}, *self.baseline[2:]),
                         (*self.baseline[:-1], {stem + ".png": (2, 1, "0" * 64)}),
                         ({}, {}, None, 1, {})):
            with self.subTest(), self.assertRaises(plan.Unavailable):
                plan.plan_current_create(self.raw, lambda: self.receipt, lambda: baseline)
        with self.assertRaises(plan.Unavailable):
            plan.plan_current_create(self.raw, Mock(side_effect=[self.receipt, (b"drift", self.png, self.profile)]),
                                     lambda: self.baseline)
        with self.assertRaises(plan.Unavailable):
            plan.plan_current_create(self.raw, lambda: self.receipt,
                                     Mock(side_effect=[self.baseline, (*self.baseline[:-2], 2, {})]))

    def test_disabled_or_wrong_app_never_mints(self):
        valid = plan.EVENT_IDENTITY | {plan.FLAG: "1", "POINTIFY_LIBRARY_EVENT": self.raw,
                                       "GITHUB_SHA": "a" * 40, "GITHUB_WORKFLOW_SHA": "a" * 40,
                                       "GH_TOKEN": "syntheticFixtureToken"}
        with patch.object(plan, "_mint_job_token") as mint:
            for changes in ({plan.FLAG: "0"}, {"GITHUB_ACTOR_ID": "31711733"},
                           {"POINTIFY_LIBRARY_WAKE": "0" * 64}, {"GITHUB_WORKFLOW_SHA": "b" * 40}):
                with self.subTest(changes=changes), self.assertRaises(plan.Unavailable):
                    plan.plan_from_workflow(valid | changes)
            mint.assert_not_called()

    def test_actual_public_at_name_is_commitment_bound_and_finite(self):
        self.assertEqual(self.receipt[0], plan._json(self.meta))
        for name in ("lunar_otter_1234", "@any_user_words", "@@lunar_otter_1234", "@lunar_otter_123", "@swift_fox_0001"):
            with self.subTest(name=name), self.assertRaises(plan.Unavailable):
                plan.validate_receipt(self.raw, self.response | {"metadata":self.meta | {"creatorName":name}})

    def test_workflow_legacy_and_typed_are_mutually_exclusive(self):
        workflow = (Path(__file__).resolve().parents[1] / ".github/workflows/community-cursor-library-event.yml").read_text()
        old, typed_and_writer = workflow.split("  plan-typed-regular-candidate:")
        typed, writer = typed_and_writer.split("  stage-and-review-current-regular:")
        self.assertIn("inputs.event == '' && vars.POINTIFY_LIBRARY_EVENT_STAGE_ENABLED == '1'", old)
        self.assertIn("inputs.wake == '' && inputs.event != ''", typed)
        self.assertIn("POINTIFY_LIBRARY_TYPED_EVENT_PLAN_ENABLED == '1'", typed)
        self.assertIn("contents: read", typed)
        self.assertNotIn("contents: write", typed)
        self.assertNotIn("stage_event_cursor_library_workflow.py", typed)
        # Preserve the read-only planner checks, and separately pin the new
        # create-only job to the exact existing protected App dispatch.
        self.assertIn("!(vars.POINTIFY_LIBRARY_TYPED_EVENT_WRITER_ENABLED == '1' && vars.POINTIFY_LIBRARY_TYPED_EVENT_REVIEW_ENABLED == '1')", typed)
        self.assertIn("github.actor == 'pointify-gallery-events[bot]'", old)
        self.assertIn("github.run_attempt == '1'", old)
        self.assertIn("needs.prove-dispatch.result == 'success' && inputs.wake == '' && inputs.event != ''", writer)
        self.assertIn("vars.POINTIFY_LIBRARY_TYPED_EVENT_WRITER_ENABLED == '1' &&", writer)
        self.assertIn("vars.POINTIFY_LIBRARY_TYPED_EVENT_REVIEW_ENABLED == '1'", writer)
        self.assertIn("environment: pointify-preview-cursor-library-event-writer", writer)
        self.assertIn("contents: write\n      id-token: write\n      pull-requests: read", writer)
        self.assertNotIn("pull-requests: write", writer)
        self.assertIn("run: python scripts/stage_typed_regular_candidate.py", writer)
        self.assertNotIn("stage_event_cursor_library_workflow.py", writer)


if __name__ == "__main__":
    import unittest
    unittest.main()
