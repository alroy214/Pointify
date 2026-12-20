"""Restricted Android UI-only review of the existing Pixel Otter inventory.

The job and its protected environment are not activated in this source draft.
There is no account creation, retry, profile editing, upload, hide or deletion.
"""
import os
import re
import shlex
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
HANDLE = re.compile(r"@pixel_otter_[0-9]{4}")
APPROVED_STATES = {"Published", "Hidden", "Draft"}
XML_PATH = "/data/local/tmp/pointify-test-allowlisted-ui.xml"


class Incomplete(Exception):
    """Only static recoverable flow status, never raw provider or subprocess output."""


def take_access(env):
    if any(env.get(k) != v for k, v in SCOPE.items()):
        raise Incomplete("Protected owner-initiated workflow identity did not match.")
    reviewed = env.pop(EXPECTED_SHA, "")
    if (not re.fullmatch(r"[0-9a-f]{40}", reviewed)
            or env.get("GITHUB_SHA") != reviewed or env.get("GITHUB_WORKFLOW_SHA") != reviewed):
        raise Incomplete("Protected exact reviewed workflow and app-control source did not match.")
    email, password, handle = (env.pop(k, "") for k in (SECRET_EMAIL, SECRET_PASSWORD, EXPECTED_HANDLE))
    if (not re.fullmatch(r"[A-Za-z0-9_.+@-]{4,128}", email) or email.count("@") != 1
            or not re.fullmatch(r"[\x21-\x7e]{8,128}", password) or "%" in password
            or not HANDLE.fullmatch(handle)):
        raise Incomplete("Fixed protected test-account inputs are absent or not representable without logging.")
    return email, password, handle


def adb(*args, data=None, timeout=25, phase="emulator command"):
    result = subprocess.run(("adb", *args), input=data, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, timeout=timeout, check=False)
    if result.returncode:
        raise Incomplete(f"Protected emulator step failed: {phase}.")
    return result.stdout


def body():
    # Retry only a read-only screen observation, never login or a tap.
    for attempt in range(3):
        try:
            adb("shell", "uiautomator", "dump", "--compressed", XML_PATH, phase="native screen observation")
            raw = adb("shell", "cat", XML_PATH, phase="private screen read")
            if len(raw) > 256_000:
                raise Incomplete("Protected screen observation exceeded its bounded size.")
            return ET.fromstring(raw)
        except ET.ParseError:
            if attempt == 2:
                raise Incomplete("Protected emulator returned incomplete native screen data.") from None
        except Incomplete:
            if attempt == 2:
                raise
        finally:
            # A cleanup failure stops the protected runner.
            adb("shell", "rm", "-f", XML_PATH, phase="private screen cleanup")
        time.sleep(.9)


def tags(node):
    # Exact native accessibility labels only; never output a raw tree.
    return {value.strip() for attribute in ("text", "content-desc")
            for value in re.split(r"\n|, ", node.get(attribute, "")) if value.strip()}


def center(node):
    match = BOUNDS.fullmatch(node.get("bounds", ""))
    if not match:
        raise Incomplete("Expected Android control did not have visible bounds.")
    a, b, c, d = map(int, match.groups())
    if a >= c or b >= d:
        raise Incomplete("Expected Android control did not have visible bounds.")
    return (a + c) // 2, (b + d) // 2


def locate(root, label):
    candidates = [n for n in root.iter("node") if n.get("package") == PACKAGE and label in tags(n)]
    if not candidates:
        raise Incomplete("Required protected native account control was not visible.")
    return candidates


def find(tree, label):
    return [n for n in tree.iter("node") if n.get("package") == PACKAGE and label in tags(n)]


def you(tree, *, hold=False):
    item = max(locate(tree, "You"), key=lambda n: center(n)[1])
    x, y = map(str, center(item))
    if hold:
        adb("shell", "input", "swipe", x, y, x, y, "760")
    else:
        adb("shell", "input", "tap", x, y)
    time.sleep(.8)


def secure_submit(tree, email, password):
    # Last XML operation takes place before any secret enters the UI. The
    # launcher forces a restart after the fixed submit to destroy form state
    # before ANY subsequent XML, even on failed login.
    locate(tree, "Email")
    locate(tree, "Password")
    inputs = sorted((n for n in tree.iter("node") if n.get("package") == PACKAGE
                     and n.get("class", "").endswith("EditText")), key=lambda n: center(n)[1])
    submit = [n for n in locate(tree, "Sign in") if n.get("clickable") == "true"]
    if len(inputs) != 2 or len(submit) != 1:
        raise Incomplete("Expected unfilled email/password form was not independently identified.")
    (ex, ey), (px, py), (sx, sy) = map(center, (*inputs, submit[0]))
    # No secret argv or host files. Device's transient input command is fed via
    # private ADB stdin, on the isolated runner, with no command tracing/error output.
    commands = (
        f"input tap {ex} {ey}\ninput text {shlex.quote(email)}\n"
        f"input tap {px} {py}\ninput text {shlex.quote(password)}\n"
        f"input tap {sx} {sy}\n"
    ).encode("ascii")
    adb("shell", "sh", "-s", data=commands, phase="one native credential submission")
    time.sleep(10)
    adb("shell", "am", "force-stop", PACKAGE, phase="private process restart")


def launch():
    adb("shell", "monkey", "-p", PACKAGE, "-c", "android.intent.category.LAUNCHER", "1", phase="native app launch")
    time.sleep(2)


def exact_handle_visible(tree, expected):
    return {tag for node in tree.iter("node") if node.get("package") == PACKAGE
            for tag in tags(node) if re.fullmatch(r"@[a-z_]+_[0-9]{4}", tag)} == {expected}


def own_state(tree):
    # Only syntactically scoped visibility for the fixed Vector card. No detail,
    # overflow or modification tap; no inference of hidden slot/document IDs.
    parents = {child: p for p in tree.iter() for child in p}
    cards = set()
    for badge in find(tree, "My design"):
        node = badge
        for _ in range(4):
            node = parents.get(node)
            if node is None:
                break
            parts = list(node.iter("node"))
            if len(parts) > 26:
                break
            visible = set().union(*(tags(part) for part in parts))
            status = visible & APPROVED_STATES
            if {"Vector", "My design"} <= visible and len(status) == 1:
                cards.add((center(node), next(iter(status))))
                break
    if len(cards) != 1:
        raise Incomplete("The allowlisted own Vector card was absent or ambiguous; no account action was taken.")
    return next(iter(cards))[1]


def run(apk, env):
    email, password, expected = take_access(env)
    try:
        adb("shell", "wm", "size", "1080x1920")
        adb("shell", "wm", "density", "320")
        # Prevent system autofill or IME layout shifts on this disposable device.
        adb("shell", "settings", "put", "secure", "autofill_service", "null")
        adb("shell", "settings", "put", "secure", "show_ime_with_hard_keyboard", "0")
        adb("install", apk, timeout=60, phase="signed APK installation")
        if not re.search(rb"(?m)^\s*versionName=.*1262(?:\s|$)", adb("shell", "dumpsys", "package", PACKAGE)):
            raise Incomplete("Installed package did not attest the exact Preview version.")
        launch()
        you(body())
        unfilled = body()
        secure_submit(unfilled, email, password)
        del email, password, unfilled
        launch()
        you(body(), hold=True)
        verified = False
        for _ in range(5):
            account = body()
            if exact_handle_visible(account, expected) and not find(account, "Send verification email"):
                verified = True
                break
            time.sleep(.8)
        if not verified:
            raise Incomplete("Independent approved Pixel Otter profile identity was not established.")
        print("Verified the protected test-account profile identity through the native app.", flush=True)
        designs = [n for n in locate(account, "My designs") if n.get("clickable") == "true"]
        if len(designs) != 1:
            raise Incomplete("The single native own-designs disclosure was not verified.")
        x, y = map(str, center(designs[0]))
        adb("shell", "input", "tap", x, y)
        time.sleep(2)
        state = own_state(body())
        print(f"Own Vector inventory card observed: {state}. No publication or account-edit action.", flush=True)
    finally:
        # The hosted device and session are not reused or exported.
        adb("shell", "am", "force-stop", PACKAGE)
        adb("shell", "pm", "clear", PACKAGE)


if __name__ == "__main__":
    try:
        run(sys.argv[1], os.environ)
    except Incomplete as error:
        raise SystemExit(str(error)) from None
    except Exception:
        raise SystemExit("Protected native inventory rehearsal did not complete; no upload was attempted.") from None
