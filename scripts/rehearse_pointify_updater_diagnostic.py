"""Disposable Android: original Settings click path with enum-only failure diagnostics."""
import argparse
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = "com.alroy.pointify.preview"
XML = "/data/local/tmp/pointify-updater-1403-rehearsal.xml"
FAILURES = {
    "TARGET_CHANGED", "ENQUEUE", "DOWNLOAD_ROW_MISSING", "DOWNLOAD_REJECTED",
    "DOWNLOAD_RATE_LIMITED", "SIZE_MISMATCH", "DIGEST_MISMATCH", "CACHE_PREPARE",
    "DESCRIPTOR_OPEN", "COPY", "CACHE_SYNC", "ARCHIVE_READ", "PACKAGE_MISMATCH",
    "VERSION_MISMATCH", "SIGNER_MISMATCH", "CACHE_PROMOTE", "CLEANUP",
    "TRANSFER_STATE", "TRANSFER_NOTICE", "UNEXPECTED_IO", "UNEXPECTED_SECURITY", "UNEXPECTED_ARGUMENT",
}
INSTALLERS = {"com.android.packageinstaller", "com.google.android.packageinstaller"}
phase = "install"
WIDTH, HEIGHT = 1080, 1920

def adb(*args, timeout=10):
    result = subprocess.run(("adb", *args), capture_output=True, timeout=timeout, check=True)
    if len(result.stdout) > 1_000_000:
        raise RuntimeError
    return result.stdout

def tree():
    adb("shell", "uiautomator", "dump", "--compressed", XML, timeout=12)
    try:
        return ET.fromstring(adb("shell", "cat", XML))
    finally:
        adb("shell", "rm", "-f", XML)

def targets(root, caption, package=PKG):
    return [n for n in root.iter() if n.get("package") == package and
            caption in (n.get("text"), n.get("content-desc"))]

def tap(root, caption, hold=False, package=PKG):
    parents = {k:p for p in root.iter() for k in p}
    actions = set()
    for node in targets(root, caption, package):
        for _ in range(4):
            if node is None or node.get("package") != package:
                break
            if node.get("long-clickable" if hold else "clickable") == "true" and node.get("enabled") == "true":
                actions.add(node)
                break
            node = parents.get(node)
    node, = actions
    box = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    x, y, right, bottom = map(int, box.groups())
    if not 0 <= x < right <= WIDTH or not 0 <= y < bottom <= HEIGHT:
        raise RuntimeError
    cx, cy = str((x+right)//2), str((y+bottom)//2)
    if hold:
        adb("shell", "input", "swipe", cx, cy, cx, cy, "760")
    else:
        adb("shell", "input", "tap", cx, cy)

def find_visible(caption, scroll=False):
    for _ in range(8):
        root = tree()
        if targets(root, caption):
            return root
        if scroll and any(n.get("package") == PKG for n in root.iter()):
            adb("shell", "input", "swipe", "540", "1480", "540", "700", "420")
        time.sleep(.35)
    raise RuntimeError

def open_install_consent():
    settings = "com.android.settings"
    tap(find_visible("Install update"), "Install update")
    admitted_source = False
    for _ in range(8):
        root = tree()
        if any(targets(root, "Install", installer) and targets(root, "Pointify Preview", installer)
               for installer in INSTALLERS):
            # The proof stops at native consent. Never use adb install -r or click Install here.
            print("pointify-updater-installer=android_consent_visible_no_upgrade", flush=True)
            return
        if not admitted_source and targets(root, "Allow from this source", settings):
            tap(root, "Allow from this source", package=settings)
            adb("shell", "input", "keyevent", "KEYCODE_BACK")
            tap(find_visible("Install update"), "Install update")
            admitted_source = True
        time.sleep(.5)
    raise RuntimeError

def bounded_markers(lines):
    tap_marker = "settings_download_tap_v2"
    if tap_marker not in lines:
        return None, False, ()
    allowed = {"ENQUEUED", "ROW_MISSING", "WAITING", "RUNNING", "PAUSED", "READY", "FAILED"}
    first_failure = None
    states = []
    for line in lines[lines.index(tap_marker) + 1:]:
        if line.startswith("stage=") and line[6:] in FAILURES and first_failure is None:
            first_failure = line[6:]
        if line.startswith("provider=") and line[9:] in allowed and line[9:] not in states:
            states.append(line[9:])
    return first_failure, True, tuple(states)


def diagnostic_markers(pid):
    logs = adb("logcat", "-b", "main", "-d", "-v", "raw", "--pid=" + pid,
               "PointifyUpdater:W", "*:S").decode("utf-8", "replace")
    return bounded_markers([line.strip() for line in logs.splitlines()])


def report_download(pid):
    first, tap_seen, states = diagnostic_markers(pid)
    print("pointify-updater-observation=tap:" + ("registered" if tap_seen else "missing") +
          ";provider:" + (",".join(states) or "not_seen") +
          ";first_failure:" + (first or "not_seen"), flush=True)
    return first, tap_seen, states


def run(apk, instrumented, expect_signer_rejection):
    global phase
    adb("install", apk, timeout=60)
    state = adb("shell", "dumpsys", "package", PKG)
    if not re.search(rb"(?m)^\s*versionCode=101403\b", state):
        raise RuntimeError
    if expect_signer_rejection:
        permission = rb"(?m)^\s*android\.permission\.DOWNLOAD_WITHOUT_NOTIFICATION: granted=true(?:[,\s]|$)"
        if not re.search(permission, state):
            print("pointify-updater-negative=hidden_download_permission_not_granted", flush=True)
            raise RuntimeError
        print("pointify-updater-negative=hidden_download_permission_granted", flush=True)
    adb("shell", "wm", "size", f"{WIDTH}x{HEIGHT}")
    adb("shell", "wm", "density", "320")
    adb("shell", "am", "start", "-W", "-n", PKG + "/com.alroy.pointify.MainActivity")
    phase = "settings_launcher_control"
    tap(find_visible("Settings"), "Settings", hold=True)
    print("pointify-updater-navigation=observed_unique_settings_hold_sent", flush=True)
    phase = "settings_detail"
    find_visible("Pointer behavior")
    print("pointify-updater-navigation=settings_detail_verified", flush=True)
    phase = "app_updates_panel"
    find_visible("App updates", scroll=True)
    print("pointify-updater-navigation=app_updates_panel_visible", flush=True)
    phase = "preview_channel"
    tap(find_visible("Preview", scroll=True), "Preview")
    print("pointify-updater-navigation=preview_channel_selected", flush=True)
    phase = "check"
    tap(find_visible("Check for updates", scroll=True), "Check for updates")
    phase = "offer"
    candidate = find_visible("Update now", scroll=True)
    rows = [n.get("text", "") for n in candidate.iter() if n.get("package") == PKG]
    if not any("0.2.34-preview-1476" in text for text in rows):
        raise RuntimeError
    phase = "download_once"
    pid = adb("shell", "pidof", PKG).decode("ascii").strip()
    if not re.fullmatch(r"[1-9][0-9]{0,8}", pid):
        raise RuntimeError
    adb("logcat", "-b", "main", "-c")
    tap(candidate, "Update now")
    end = time.monotonic() + 70
    dismissed_download_notices = False
    while time.monotonic() < end:
        root = tree()
        if (not dismissed_download_notices and targets(root, "Get background notifications?") and
                targets(root, "You started a download. Allow optional background notices? The download continues either way.") and
                targets(root, "Keep off")):
            tap(root, "Keep off")
            dismissed_download_notices = True
            print("pointify-updater-observation=optional_download_prompt_dismissed_keep_off", flush=True)
            continue
        if targets(root, "Install update"):
            if expect_signer_rejection:
                report_download(pid)
                print("pointify-updater-negative=unexpected_ready_do_not_install", flush=True)
                raise RuntimeError
            print("pointify-updater-download=verified_ready", flush=True)
            phase = "installer_consent"
            open_install_consent()
            return
        if targets(root, "Couldn’t download or check the update. Try again."):
            first, tap_marker_seen, _ = report_download(pid)
            if instrumented and not tap_marker_seen:
                print("pointify-updater-negative=tap_logger_missing", flush=True)
                raise RuntimeError
            if tap_marker_seen:
                print("pointify-updater-negative=tap_logger_verified", flush=True)
            unavailable = "UNCLASSIFIED" if instrumented else "IMMUTABLE_ORIGINAL_UNINSTRUMENTED"
            print("pointify-updater-download=failed;first_stage=" + (first or unavailable), flush=True)
            if expect_signer_rejection and first == "SIGNER_MISMATCH":
                print("pointify-updater-negative=expected_signer_rejection;no_install", flush=True)
                return
            raise RuntimeError
        time.sleep(.7)
    report_download(pid)
    print("pointify-updater-download=timeout", flush=True)
    raise RuntimeError

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("apk")
    parser.add_argument("--instrumented", action="store_true")
    parser.add_argument("--expect-signer-rejection", action="store_true")
    options = parser.parse_args()
    try:
        run(options.apk, options.instrumented or options.expect_signer_rejection, options.expect_signer_rejection)
    except Exception:
        print("pointify-updater-rehearsal-stopped;phase=" + phase, file=sys.stderr)
        sys.exit(1)
