"""One protected, read-only native Mint Frame reconciliation. No publication controls."""
import os
import re
import json
import subprocess
import sys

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
    result = subprocess.run(("adb", *args), input=data, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, timeout=timeout, check=False,
                            env={k: v for k, v in os.environ.items()
                                 if k not in (SECRET_EMAIL, SECRET_PASSWORD)})
    if result.returncode:
        raise Incomplete(f"Protected emulator step failed: {phase}.")
    return result.stdout


def run(app, instrument, env):
    verify_workflow(env)
    email, password, _ = take_access(env)
    adb("install", app, timeout=60, phase="reviewed debug target installation")
    adb("install", instrument, timeout=60, phase="reviewed instrumentation installation")
    if not re.search(rb"(?m)^\s*versionName=.*1020(?:\s|$)", adb("shell", "dumpsys", "package", PACKAGE)):
        raise Incomplete("Installed diagnostic target is not the expected Preview 1020 source variant.")
    private_input = "files/pointify-mint-read-once.json"
    create = ("run-as " + PACKAGE + " sh -c 'umask 077; set -C; mkdir -p files; cat > " + private_input + "'")
    clear = "run-as " + PACKAGE + " rm -f " + private_input
    requested = json.dumps({"email": email, "password": password}, separators=(",", ":")).encode("ascii")
    del email, password
    try:
        # Own debuggable package only, on this fresh emulator; no credential appears in argv.
        adb("shell", "-T", create, data=requested, phase="one private same-app input transfer")
        del requested
        # No Activity, app routing or lifecycle side effects. Only first-party SDK sign-in then owner reads.
        reply = adb("shell", "am", "instrument", "-w", "-r", "-e", "class",
                    "'com.alroy.pointify.PreviewMintFrameOwnerDiagnosticTest#observeMintAfterOneFreshSdkSignIn'",
                    "com.alroy.pointify.preview.test/androidx.test.runner.AndroidJUnitRunner",
                    timeout=90, phase="exact single native sign-in and owner read")
    finally:
        adb("shell", "-T", clear, phase="private same-app input cleanup")
    if len(reply) > 32768 or not re.search(rb"(?m)^INSTRUMENTATION_CODE: -1\r?$", reply):
        raise Incomplete("Native owner reader did not complete cleanly; state remains unproven.")
    entries = re.findall(rb"(?m)^INSTRUMENTATION_STATUS: pointifyMintObservation=(.{1,128})\r?$", reply)
    if len(entries) != 1:
        raise Incomplete("Native owner reader did not return one bounded observation.")
    outcome = entries[0].decode("ascii").rstrip("\r")
    shape = r"found\|(?:[1-9]|10)\|(?:published|draft|hidden|account_hidden)\|[0-9]{1,12}\|[0-9]{1,9}\|(?:[0-9]{1,12}\|[0-9]{1,9}|-\|-)"
    if outcome not in ("not_observed", "unproven") and not re.fullmatch(shape, outcome):
        raise Incomplete("Native owner reader result was not in the fixed output schema.")
    print(f"Mint Frame native observation: {outcome}", flush=True)


if __name__ == "__main__":
    try:
        if len(sys.argv) != 3:
            raise Incomplete("Exactly one reviewed target and one instrumentation APK are required.")
        run(sys.argv[1], sys.argv[2], os.environ)
    except Incomplete as error:
        if error.args and re.fullmatch(r"[A-Za-z0-9 .;,-]{1,130}", str(error)):
            raise SystemExit(str(error)) from None
        raise SystemExit("Protected native read stopped; no write or retry was attempted.") from None
    except Exception:
        raise SystemExit("Protected native read stopped; no write or retry was attempted.") from None
