"""Disposable stock Android; one app-owned download, never install 1476."""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = "com.alroy.pointify.preview"
XML = "/data/local/tmp/pointify-updater-1403-rehearsal.xml"
phase = "install"
WIDTH, HEIGHT = 1080, 1920

def adb(*args, timeout=10):
    result = subprocess.run(("adb", *args), capture_output=True, timeout=timeout, check=True)
    if len(result.stdout) > (8_000_000 if args[:2] == ("exec-out", "screencap") else 1_000_000):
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
            adb("shell", "input", "swipe", "1050", "2110", "1050", "900", "480")
        time.sleep(.35)
    raise RuntimeError

def run():
    global phase
    adb("install", sys.argv[1], timeout=60)
    state = adb("shell", "dumpsys", "package", PKG)
    if not re.search(rb"(?m)^\s*versionCode=101403\b", state):
        raise RuntimeError
    adb("shell", "wm", "size", f"{WIDTH}x{HEIGHT}")
    adb("shell", "wm", "density", "320")
    adb("shell", "am", "start", "-W", "-n", PKG + "/com.alroy.pointify.MainActivity")
    def describe(root, stage):
        print("pointify-updater-observation=" + stage, flush=True)
        for label in ("Home", "Settings", "Pointer behavior", "Pointer behavior and app preferences",
                      "App appearance", "App updates", "Preview", "Check for updates",
                      "Sign in", "Continue", "Not now", "Allow", "Don’t allow"):
            captions = targets(root, label)
            parents = {child: parent for parent in root.iter() for child in parent}
            short, long = set(), set()
            for node in captions:
                for _ in range(4):
                    if node is None or node.get("package") != PKG:
                        break
                    if node.get("enabled") == "true":
                        if node.get("clickable") == "true":
                            short.add(node)
                        if node.get("long-clickable") == "true":
                            long.add(node)
                    node = parents.get(node)
            if captions:
                print(f"route:{label};captions={min(len(captions),9)};click={min(len(short),9)};hold={min(len(long),9)}", flush=True)
        print("foreground:app=" + str(int(any(n.get("package") == PKG for n in root.iter())))
              + ";system=" + str(int(any(n.get("package") in {"com.android.permissioncontroller",
                  "com.google.android.permissioncontroller", "com.android.systemui"} for n in root.iter()))), flush=True)

    phase = "stock_signed_out_observation"
    before = tree()
    describe(before, "before_known_settings_tap")
    after = before
    if targets(before, "Settings"):
        phase = "ordinary_settings_short_tap"
        try:
            tap(before, "Settings")
        except ValueError:
            print("pointify-updater-observation=known_settings_action_not_unique", flush=True)
        else:
            time.sleep(1.2)
            after = tree()
            describe(after, "after_known_settings_tap")
    phase = "fresh_stock_screenshot"
    image = adb("exec-out", "screencap", "-p")
    if not image.startswith(b"\x89PNG\r\n\x1a\n"):
        raise RuntimeError
    with open(sys.argv[2], "xb") as out:
        out.write(image)
    print("pointify-updater-observation=complete_no_download_no_account", flush=True)

if __name__ == "__main__":
    try:
        run()
    except Exception:
        print("pointify-updater-rehearsal-stopped;phase=" + phase, file=sys.stderr)
        sys.exit(1)
