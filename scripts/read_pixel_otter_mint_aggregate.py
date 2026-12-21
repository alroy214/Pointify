"""Protected single read-only Mint reconciliation. No UI or publication commands."""
import os
import re
import json
import sys
import subprocess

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
INPUT = "files/pointify-mint-read-once.json"
TEST = "com.alroy.pointify.PreviewMintFrameOwnerDiagnosticTest#observeExistingNamedBackupTitlesWithoutRestoreOrPublication"
PACKAGE_TEST = "com.alroy.pointify.preview.test/androidx.test.runner.AndroidJUnitRunner"

class Incomplete(Exception):
    pass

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


def adb(*args, data=None, timeout=45):
    response = subprocess.run(("adb", *args), input=data, capture_output=True, timeout=timeout,
                              env={k:v for k,v in os.environ.items() if k not in (SECRET_EMAIL, SECRET_PASSWORD)})
    if response.returncode or len(response.stdout) > 65536:
        raise Incomplete("adb unavailable")
    return response.stdout

def aggregate(raw):
    if len(raw) > 65536:
        raise Incomplete("bad result length")
    matches = re.findall(rb"(?m)^INSTRUMENTATION_STATUS: pointifyNamedBackupInventory=(local=([01]{3});backup=([01]{3});same_profile=([0-8]);bank=(present|missing))\r?$", raw)
    if len(matches) != 1 or not re.search(rb"(?m)^INSTRUMENTATION_CODE: -1\r?$", raw) or not re.search(
        rb"(?m)^OK \(1 test\)\r?$", raw
    ):
        raise Incomplete("diagnostic did not finish successfully")
    summary, _, bank, count, present = matches[0]
    if (present == b"missing" and (bank != b"000" or count != b"0")) or (count != b"0" and bank != b"111"):
        raise Incomplete("inconsistent inventory")
    return summary.decode("ascii")

def run(app, instrument):
    verify_workflow(os.environ)
    email, password, _ = take_access(os.environ)
    adb("install", app, timeout=60)
    adb("install", instrument, timeout=60)
    if not re.search(rb"(?m)^\s*versionName=.*6130(?:\s|$)", adb("shell", "dumpsys", "package", PACKAGE)):
        raise Incomplete("unexpected installed variant")
    native = "run-as " + PACKAGE
    try:
        adb("shell", "-T", native + " sh -c 'umask 077; set -euC; mkdir -p files; cat > " + INPUT + "'",
            data=json.dumps({"email": email, "password": password}).encode("ascii"))
        del email, password
        result = adb("shell", "am", "instrument", "-w", "-r", "-e", "class", "'" + TEST + "'", PACKAGE_TEST, timeout=110)
        observed = aggregate(result)
    finally:
        adb("shell", native + " rm -f " + INPUT)
    print("pointify-existing-named-backup=" + observed, flush=True)

if __name__ == "__main__":
    try:
        if sys.argv[1:] == ["--self-test"]:
            positive = b"INSTRUMENTATION_STATUS: pointifyNamedBackupInventory=local=000;backup=111;same_profile=1;bank=present\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n"
            assert aggregate(positive) == "local=000;backup=111;same_profile=1;bank=present"
            for bad in (positive + positive, positive.replace(b"bank=present", b"bank=missing"),
                        positive.replace(b"backup=111", b"backup=110"), positive.replace(b"OK (1 test)", b"FAILURES")):
                try:
                    aggregate(bad)
                except Incomplete:
                    continue
                raise RuntimeError("fixture was not refused")
            print("Private inventory output boundary fixtures passed.")
        else:
            if len(sys.argv) != 3:
                raise Incomplete("unexpected arguments")
            run(sys.argv[1], sys.argv[2])
    except Exception:
        print("RED: read-only Mint inventory aggregate unavailable; no publication attempted.", file=sys.stderr)
        sys.exit(1)
