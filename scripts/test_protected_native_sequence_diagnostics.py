"""Offline-only coverage of the protected native runner's logging and stop behavior."""
import contextlib
import io
import subprocess
import unittest
from unittest.mock import Mock, patch

import rehearse_pixel_otter_inventory as driver

PRIVATE = "private_do_not_emit_123@example.invalid"


class RedactedOwnerSequenceTest(unittest.TestCase):
    def setUp(self):
        driver.PHASE, driver.RECIPE = "workflow_identity", "none"

    def test_plain_exception_cannot_put_args_or_stderr_in_failure_line(self):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            driver.mark("owner_preflight_result", "MINT")
        line = driver.redacted_failure(RuntimeError(PRIVATE))
        self.assertEqual(out.getvalue(), "pointify-phase=owner_preflight_result;recipe=MINT\n")
        self.assertEqual(line, "RED: phase=owner_preflight_result;recipe=MINT;reason=unavailable;no retry or next cursor")
        self.assertNotIn(PRIVATE, line)

    def test_adb_deadline_and_exit_never_expose_output(self):
        with patch.object(driver.subprocess, "run", return_value=Mock(returncode=1, stdout=PRIVATE.encode())):
            with self.assertRaises(driver.StageStop) as seen:
                driver.adb("offline-probe")
            self.assertEqual(seen.exception.reason, "adb_exit")
        with patch.object(driver.subprocess, "run", side_effect=subprocess.TimeoutExpired(PRIVATE, 1)):
            with self.assertRaises(driver.StageStop) as seen:
                driver.adb("offline-probe")
            self.assertEqual(seen.exception.reason, "adb_deadline")
            self.assertNotIn(PRIVATE, driver.redacted_failure(seen.exception))

    def test_private_transport_stops_if_fifo_creation_fails_and_never_masks_phase(self):
        # Prove the old semicolon chain masked a failed mkfifo, without creating any files.
        stub = "mkfifo(){ return 1; }; cat(){ return 0; }; "
        self.assertEqual(subprocess.run(["sh", "-c", stub + "set -C; mkfifo x y; cat"]).returncode, 0)
        self.assertNotEqual(subprocess.run(["sh", "-c", stub + "set -euC; mkfifo x y; cat"]).returncode, 0)
        commands = []
        def adb(*args, **kwargs):
            commands.append(args)
            if "dumpsys" in args:
                return b"versionName=0.2.32-preview-1020\n"
            if any("mkfifo" in arg for arg in args):
                self.assertIn("set -euC", args[-1])
                self.assertIn("test -p files/pointify-live-owner-command", args[-1])
                raise driver.StageStop("adb_exit")
            if any("rm -f" in arg for arg in args):
                raise driver.StageStop("adb_deadline")
            return b""
        with patch.object(driver, "verify_workflow"), \
                patch.object(driver, "take_access", return_value=(PRIVATE, "offline_fake", "@pixel_otter_0260")), \
                patch.object(driver, "adb", side_effect=adb), \
                patch.object(driver, "create_and_publish") as publish, \
                contextlib.redirect_stdout(io.StringIO()) as out:
            with self.assertRaises(driver.StageStop) as seen:
                driver.run("fixture.apk", "fixture-test.apk", {})
        publish.assert_not_called()
        self.assertFalse(any("instrument" in args for args in commands))
        self.assertEqual(driver.PHASE, "private_pipe_setup")
        self.assertEqual(seen.exception.reason, "adb_exit")
        self.assertNotIn(PRIVATE, out.getvalue() + driver.redacted_failure(seen.exception))

    def test_missing_actual_github_artwork_stops_before_amber_no_retry(self):
        def adb(*args, **kwargs):
            if "dumpsys" in args:
                return b"versionName=0.2.32-preview-1020\n"
            if any("; cat files/pointify-live-owner-proof" in arg for arg in args):
                return next(replies)
            return b""
        replies = iter((b"not_observed\n", b"found|4|published|1797865000|100|1797865010|200\n"))
        with patch.object(driver, "verify_workflow"), \
                patch.object(driver, "take_access", return_value=(PRIVATE, "offline_fake", "@pixel_otter_0260")), \
                patch.object(driver, "adb", side_effect=adb), \
                patch.object(driver.subprocess, "Popen", return_value=Mock(poll=lambda: 0)), \
                patch.object(driver, "inspect_github", return_value=None) as github, \
                patch.object(driver, "create_and_publish") as publish, \
                contextlib.redirect_stdout(io.StringIO()) as out:
            with self.assertRaises(driver.StageStop) as seen:
                driver.run("fixture.apk", "fixture-test.apk", {})
        publish.assert_called_once_with(driver.RECIPES[0])
        self.assertEqual(github.call_count, 2)
        self.assertEqual(driver.PHASE, "github_after_submit")
        self.assertEqual(seen.exception.reason, "github_not_live")
        self.assertNotIn("AMBER", out.getvalue())
        self.assertNotIn(PRIVATE, out.getvalue() + driver.redacted_failure(seen.exception))


if __name__ == "__main__":
    unittest.main()
