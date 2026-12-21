"""Disposable stock Android; one app-owned download, never install 1476."""
import re
import subprocess
import sys
import time
import threading
import xml.etree.ElementTree as ET

PKG = "com.alroy.pointify.preview"
XML = "/data/local/tmp/pointify-updater-1403-rehearsal.xml"
REASONS = {
    "enqueue_permission": re.compile(r"(?i)DOWNLOAD_WITHOUT_NOTIFICATION|DownloadProvider.*Permission Denial"),
    "http_failure": re.compile(r"(?i)unhandled http code|failed with status (?:40[0-9]|50[0-9])|too many redirects"),
    "transfer_io": re.compile(r"(?i)downloadthread.*(?:file error|insufficient space|failed to.*file)|downloadmanager.*cannot resume"),
    "tls_or_network": re.compile(r"(?i)(?:downloadthread|downloadmanager).*?(?:handshake|ssl|unknownhost|connection refused)"),
}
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

def targets(root, caption):
    return [n for n in root.iter() if n.get("package") == PKG and
            caption in (n.get("text"), n.get("content-desc"))]

def tap(root, caption, hold=False):
    parents = {k:p for p in root.iter() for k in p}
    actions = set()
    for node in targets(root, caption):
        for _ in range(4):
            if node is None or node.get("package") != PKG:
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

def collect_provider(stop, observed):
    while not stop.wait(.4):
        try:
            dump = adb("shell", "dumpsys", "activity", "provider", "com.android.providers.downloads/.DownloadProvider", timeout=3)
            for line in dump.decode("utf-8", "replace").splitlines():
                # Never sample another row. Externally visible exact target identifier only.
                if "1476.apk" not in line:
                    continue
                observed.add("exact_provider_row_visible")
                for match in re.finditer(r"(?i)\b(?:status|reason)\s*=\s*([0-9]{1,4})\b", line):
                    observed.add("provider_code_" + match[1])
        except (subprocess.SubprocessError, RuntimeError):
            continue

def run():
    global phase
    adb("install", sys.argv[1], timeout=60)
    state = adb("shell", "dumpsys", "package", PKG)
    if not re.search(rb"(?m)^\s*versionCode=101403\b", state):
        raise RuntimeError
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
    stop, observed = threading.Event(), set()
    monitor = threading.Thread(target=collect_provider, args=(stop, observed), daemon=True)
    monitor.start()
    try:
        adb("logcat", "-c")
        tap(candidate, "Update now")
        end = time.monotonic() + 70
        outcome = "inconclusive"
        while time.monotonic() < end:
            root = tree()
            if targets(root, "Install update"):
                outcome = "verified_ready_no_install"
                break
            if targets(root, "Couldn’t download or check the update. Try again."):
                outcome = "transfer_or_verification_failed"
                break
            time.sleep(.7)
        logs = adb("logcat", "-d", "-v", "brief", "-s", "DownloadManager", "DownloadThread", "DownloadProvider").decode(
            "utf-8", "replace"
        )
        observed.update(key for key, pattern in REASONS.items() if pattern.search(logs))
    finally:
        stop.set()
        monitor.join(timeout=4)
    print("pointify-updater-rehearsal=" + outcome + ";observed=" + ",".join(sorted(observed)))
    if outcome != "verified_ready_no_install":
        raise RuntimeError

if __name__ == "__main__":
    try:
        run()
    except Exception:
        print("pointify-updater-rehearsal-stopped;phase=" + phase, file=sys.stderr)
        sys.exit(1)
