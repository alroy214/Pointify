"""Test the event lane without remote reads, keys or writes."""
from unittest import TestCase
from unittest.mock import patch

import stage_event_cursor_library_workflow as event
import stage_cursor_library_publication_workflow as writer
from verify_public_cursor_library_workflow import BUNDLE_DIAGNOSTICS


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

    def test_bounded_bundle_failure_survives_both_writers_without_publishing(self):
        for label in sorted(BUNDLE_DIAGNOSTICS):
            def unavailable(*args, reason=label, **kwargs):
                kwargs["note"](reason)
                raise ValueError("sensitive transport detail must not escape")

            for module, invoke, env in (
                    (event, event.stage_event, self.env),
                    (writer, writer.stage_from_workflow, writer.WRITER_ID | {
                        "GITHUB_SHA": "a" * 40, "GH_TOKEN": "syntheticFixtureToken",
                        "POINTIFY_LIBRARY_OPERATION": "refresh-public",
                    })):
                with self.subTest(label=label, writer=module.__name__), \
                        patch.object(module, "_open_verified_session", side_effect=unavailable), \
                        patch.object(module, "GitHub") as client:
                    with self.assertRaises(writer.WriterUnavailable) as failure:
                        invoke(env)
                    self.assertEqual(label, failure.exception.phase)
                    self.assertNotIn("sensitive transport", str(failure.exception))
                    client.assert_not_called()

    def test_unrecognized_reason_remains_redacted(self):
        self.assertEqual("unexpected", writer.WriterUnavailable("not-a-fixed-label").phase)
