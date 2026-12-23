"""Test the event lane without remote reads, keys or writes."""
from unittest import TestCase
from unittest.mock import patch

import stage_event_cursor_library_workflow as event
import verify_public_cursor_library_workflow as proof


class EventStageTests(TestCase):
    def setUp(self):
        self.env = event.EVENT_IDENTITY | {
            "GITHUB_SHA": "a" * 40,
            "GH_TOKEN": "syntheticFixtureToken",
            "POINTIFY_LIBRARY_WAKE": "b" * 64,
        }

    def test_uses_verified_full_public_snapshot_not_the_wake(self):
        proof = object()
        fresh = object()
        result = ("c" * 40, 2)
        with patch.object(event, "_open_verified_session", return_value=(proof, fresh)) as read, \
                patch.object(event, "GitHub") as client, \
                patch.object(event, "ManagedPublicCandidate") as candidate, \
                patch.object(event, "ManagedPublicRelease") as release, \
                patch.object(event, "refresh_existing_public_library", return_value=result) as stage:
            self.assertEqual(result, event.stage_event(self.env))
            self.assertEqual(event.AUDIENCE, read.call_args.kwargs["audience"])
            self.assertEqual(event.EVENT_IDENTITY, read.call_args.kwargs["job_identity"])
            candidate.assert_called_once_with(client.return_value, "a" * 40, open_review=False)
            self.assertIs(proof, stage.call_args.args[0])
            self.assertIs(fresh, stage.call_args.kwargs["assert_fresh"])
            self.assertIs(release.return_value, stage.call_args.kwargs["release"])
            self.assertNotIn("wake", stage.call_args.kwargs)

    def test_owner_rerun_fork_bad_wake_and_bad_token_never_reaches_render(self):
        changes = (
            {"GITHUB_ACTOR_ID": "31711733"}, {"GITHUB_TRIGGERING_ACTOR": "alroy214"},
            {"GITHUB_RUN_ATTEMPT": "2"}, {"GITHUB_REF": "refs/heads/review"},
            {"GITHUB_REPOSITORY_ID": "999"}, {"POINTIFY_LIBRARY_WAKE": "../asset"},
            {"GITHUB_EVENT_NAME": "pull_request"}, {"GH_TOKEN": "bad\nheader"},
        )
        with patch.object(event, "_open_verified_session") as read:
            for change in changes:
                with self.subTest(change=change), self.assertRaises(event.WriterUnavailable):
                    event.stage_event(self.env | change)
            read.assert_not_called()

    def test_missing_verified_snapshot_never_constructs_a_publisher(self):
        with patch.object(event, "_open_verified_session", side_effect=ValueError("hidden transport details")), \
                patch.object(event, "GitHub") as client:
            with self.assertRaises(event.WriterUnavailable):
                event.stage_event(self.env)
            client.assert_not_called()

    def test_bundle_failure_phase_survives_event_writer_without_starting_publication(self):
        # Exercise the actual verification adapter's phase propagation using only synthetic errors.
        with patch.object(proof, "_mint_job_token", return_value="fixture") as mint, \
                patch.object(proof, "_checked_get") as get, \
                patch.object(event, "GitHub") as client:
            for reason in sorted(proof.BUNDLE_DIAGNOSTICS):
                get.side_effect = proof._BundleUnavailable(reason)
                with self.subTest(reason=reason), self.assertRaises(event.WriterUnavailable) as failure:
                    event.stage_event(self.env)
                self.assertEqual(reason, failure.exception.phase)
            self.assertEqual(len(proof.BUNDLE_DIAGNOSTICS), mint.call_count)
            client.assert_not_called()

    def test_unknown_phase_never_exposes_arbitrary_transport_detail(self):
        def fail(*args, **kwargs):
            kwargs["note"]("unknown private fixture text")
            raise ValueError("private fixture error")

        with patch.object(event, "_open_verified_session", side_effect=fail), \
                patch.object(event, "GitHub") as client:
            with self.assertRaises(event.WriterUnavailable) as failure:
                event.stage_event(self.env)
            self.assertEqual("unexpected", failure.exception.phase)
            client.assert_not_called()
