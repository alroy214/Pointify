"""One protected sequence: exact native UI and bounded independent verification."""
import os
import struct
import urllib.error
import urllib.parse
import urllib.request
import re
import json
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.alroy.pointify.preview"
REF = "refs/heads/review/408-pixel-otter-once-auth-read"
WORKFLOW = "alroy214/Pointify/.github/workflows/rehearse-pointify-pixel-otter-inventory.yml@" + REF
SCOPE = {
    "GITHUB_REPOSITORY": "alroy214/Pointify", "GITHUB_REPOSITORY_ID": "1485379041",
    "GITHUB_ACTOR_ID": "31711733", "GITHUB_EVENT_NAME": "push",
    "GITHUB_REF": REF, "GITHUB_WORKFLOW_REF": WORKFLOW, "GITHUB_RUN_ATTEMPT": "1",
    "RUNNER_ENVIRONMENT": "github-hosted",
}
SECRET_EMAIL = "POINTIFY_PIXEL_OTTER_EMAIL"
SECRET_PASSWORD = "POINTIFY_PIXEL_OTTER_PASSWORD"
EXPECTED_HANDLE = "POINTIFY_PIXEL_OTTER_EXPECTED_HANDLE"
EXPECTED_SHA = "POINTIFY_PIXEL_OTTER_REVIEWED_SHA"
BOUNDS = re.compile(r"\[(\d+),(\d+)]\[(\d+),(\d+)]")


class Incomplete(Exception):
    """Only static recoverable flow status, never raw provider or subprocess output."""


PHASE = "workflow_identity"
RECIPE = "none"
STAGES = frozenset({
    "workflow_identity", "account_inputs", "emulator_settings", "target_install",
    "instrument_install", "package_fence", "private_pipe_setup", "instrument_start",
    "owner_preflight_command", "owner_preflight_result", "preexisting_github",
    "native_ui_submit", "native_launcher_resolve", "native_launcher_start", "native_account_check", "owner_after_submit_command", "owner_after_submit_result",
    "native_account_confirmed",
    "native_library_open",
    "native_duplicate_check",
    "native_editor_open",
    "native_editor_shape",
    "native_editor_fill",
    "native_editor_outline",
    "native_editor_geometry",
    "native_save_prepare",
    "native_save_confirm",
    "native_local_proof",
    "native_share_open",
    "native_publish_tap",
    "github_after_submit", "native_owner_receipt", "session_finished", "private_input_cleanup",
})
REASONS = frozenset({
    "unavailable", "adb_exit", "adb_deadline", "owner_state_unproven",
    "existing_local_inventory_missing_or_ineligible", "existing_design_control_unconfirmed",
    "existing_owner_receipt_conflict", "existing_owner_receipt_unavailable",
    "editor_slider_caption_unavailable", "editor_slider_action_node_unavailable",
    "editor_slider_range_unavailable", "editor_slider_action_rejected", "editor_slider_raw_value_mismatch",
    "editor_slider_touch_unproven",
    "instrument_start_unproven", "instrument_bootstrap_unavailable", "instrument_auth_unavailable",
    "command_transport_unavailable", "launcher_identity_unproven", "launcher_start_unavailable",
    "account_tree_unavailable", "account_route_unavailable", "account_login_visible", "account_identity_unconfirmed",
    "live_owner_github_disagree", "new_native_not_verified", "github_not_live",
    "owner_exact_nonpublic_needs_bound_ui", "owner_ambiguous_similar_recipe",
})


OWNER_PROOF_CODES = frozenset({
    "BOOTSTRAP", "PENDING_WRITES", "SESSION", "PROFILE_INITIAL", "INVENTORY",
    "CLASSIFICATION", "NEAR_VECTOR", "ANONYMOUS_WITNESS", "ROW_REREAD",
    "PROFILE_FINAL", "TRANSPORT", "MATCHED_NONPUBLIC",
})


class StageStop(Incomplete):
    def __init__(self, reason):
        self.reason = reason if reason in REASONS else "unavailable"


def mark(phase, recipe=None):
    global PHASE, RECIPE
    if phase not in STAGES or (recipe is not None and recipe not in {"MINT", "AMBER", "IVORY"}):
        raise StageStop("unavailable")
    PHASE = phase
    if recipe is not None:
        RECIPE = recipe
    print("pointify-phase=" + PHASE + ";recipe=" + RECIPE, flush=True)


def verify_workflow(env):
    if any(env.get(k) != v for k, v in SCOPE.items()):
        raise Incomplete("Protected owner-initiated workflow identity did not match.")
    reviewed = env.get(EXPECTED_SHA, "")
    if (not re.fullmatch(r"[0-9a-f]{40}", reviewed)
            or env.get("GITHUB_SHA") != reviewed or env.get("GITHUB_WORKFLOW_SHA") != reviewed):
        raise Incomplete("Protected exact reviewed workflow and app-control source did not match.")


def take_access(env):
    email, password, handle = (env.pop(k, "") for k in (SECRET_EMAIL, SECRET_PASSWORD, EXPECTED_HANDLE))
    if (not re.fullmatch(r"[A-Za-z0-9_.+@-]{4,128}", email) or email.count("@") != 1
            or not re.fullmatch(r"[\x21-\x7e]{8,128}", password) or "%" in password
            or handle != "@pixel_otter_0260"):
        raise Incomplete("Fixed protected test-account inputs are absent or not representable without logging.")
    return email, password, handle


def adb(*args, data=None, timeout=25, phase="emulator command"):
    try:
        result = subprocess.run(("adb", *args), input=data, stdout=subprocess.PIPE,
                                stderr=subprocess.DEVNULL, timeout=timeout, check=False,
                                env={k: v for k, v in os.environ.items()
                                     if k not in (SECRET_EMAIL, SECRET_PASSWORD)})
    except subprocess.TimeoutExpired:
        raise StageStop("adb_deadline") from None
    if result.returncode:
        raise StageStop("adb_exit")
    return result.stdout


BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
XML_PATH = "/data/local/tmp/pointify-test-allowlisted-ui.xml"

def run(app, instrument, env):
    verify_workflow(env)
    email, password, _ = take_access(env)
    adb("install", app, timeout=60, phase="install exact temporary target")
    adb("install", instrument, timeout=60, phase="install exact temporary annotation")
    if not re.search(rb"(?m)^\s*versionName=.*6130(?:\s|$)", adb("shell", "dumpsys", "package", PACKAGE)):
        raise Incomplete("Pinned package version mismatch.")
    path = "files/pointify-mint-read-once.json"
    native = "run-as " + PACKAGE
    try:
        adb("shell", "-T", native + " sh -c 'umask 077; set -euC; mkdir -p files; cat > " + path + "'",
            data=json.dumps({"email": email, "password": password}).encode("ascii"), phase="one private sign-in input")
        del email, password
        raw = adb("shell", "am", "instrument", "-w", "-r", "-e", "class",
                  "'com.alroy.pointify.PreviewMintFrameOwnerDiagnosticTest#readExactMintOwnerDispositionNoUi'",
                  "com.alroy.pointify.preview.test/androidx.test.runner.AndroidJUnitRunner", timeout=95)
        if len(raw) > 32768 or not re.search(rb"(?m)^INSTRUMENTATION_CODE: -1\r?$", raw) or not re.search(
            rb"(?m)^OK \(1 test\)\r?$", raw
        ):
            raise Incomplete("Could not verify completion of the exact read.")
        observations = re.findall(rb"(?m)^INSTRUMENTATION_STATUS: pointifyMintReadOnly=([A-Z_]+)\r?$", raw)
        allowed = {
            "AUTH_UNAVAILABLE", "NO_EXACT_MATCH", "EXACT_PUBLISHED_PUBLIC_WITNESS", "UNPROVEN_OTHER",
            "MULTIPLE_EXACT", "EXACT_DRAFT", "EXACT_HIDDEN", "NEAR_MATCH",
        } | {"UNPROVEN_" + stage for stage in OWNER_PROOF_CODES if stage != "MATCHED_NONPUBLIC"}
        if len(observations) != 1 or observations[0].decode("ascii") not in allowed:
            raise Incomplete("Could not verify the allowlisted observation.")
        print("pointify-mint-read-only=" + observations[0].decode("ascii"), flush=True)
    finally:
        first_error = sys.exc_info()[0] is not None
        try:
            adb("shell", "-T", native + " rm -f " + path, phase="remove private one-time input")
        except Exception:
            if not first_error:
                raise Incomplete("Private input cleanup could not be verified.") from None


if __name__ == "__main__":
    try:
        if len(sys.argv) != 3:
            raise Incomplete("Expected diagnostics-only APK pair.")
        run(sys.argv[1], sys.argv[2], os.environ)
    except Exception:
        raise SystemExit("POINTIFY_MINT_READ_ONLY_FAILED; no publication or retry attempted") from None
