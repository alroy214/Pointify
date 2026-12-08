"""Exercise the actual minified Preview APK using Android's shell UI automation.
No app instrumentation dependencies are linked into this test.
Run only against the disposable CI emulator.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.alroy.pointify.preview"
ACTIVITY = PACKAGE + "/com.alroy.pointify.MainActivity"

def adb(*args):
    return subprocess.check_output(["adb", *args], text=True, stderr=subprocess.STDOUT, timeout=45)

def ui():
    adb("shell", "uiautomator", "dump", "/sdcard/pointify-smoke.xml")
    return ET.fromstring(adb("shell", "cat", "/sdcard/pointify-smoke.xml"))

def matches(root, label):
    return [n for n in root.iter("node") if n.get("package") == PACKAGE and
            any(label in (n.get(k) or "").splitlines() for k in ("text", "content-desc"))]

def wait_for(*labels):
    for _ in range(12):
        try:
            root = ui()
            if all(matches(root, label) for label in labels):
                return root
        except (ET.ParseError, subprocess.SubprocessError):
            pass
        time.sleep(1)
    try:
        print("Last visible UI:", ET.tostring(ui(), encoding="unicode"))
    except (ET.ParseError, subprocess.SubprocessError):
        pass
    print(adb("logcat", "-d", "-s", "AndroidRuntime:E"))
    raise AssertionError("Optimized Preview UI did not show " + repr(labels))

def tap(root, label):
    nodes = matches(root, label)
    assert nodes, label
    bounds = [tuple(map(int, re.findall(r"\d+", n.get("bounds", "")))) for n in nodes]
    valid = [b for b in bounds if len(b) == 4 and b[2] > b[0] and b[3] > b[1]]
    assert valid, label
    # On phone the bottom navigation is below any duplicate section heading.
    x1, y1, x2, y2 = max(valid, key=lambda b: b[3])
    adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))

def launch():
    result = adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    assert "Status: ok" in result, result
    return wait_for("Pointify", "Customize", "Settings")

adb("logcat", "-c")
root = launch()
tap(root, "Settings")
root = wait_for("App appearance", "Remouse on boot")
tap(root, "App appearance")
# The overview link now opens Settings at the appearance section, not its top.
root = wait_for("Settings", "Theme")
tap(root, "Back")
root = wait_for("Pointify", "App appearance", "Expand Settings")
tap(root, "Expand Settings")
# Expand is deliberately different: it must reopen at the beginning.
wait_for("Settings", "Pointer behavior")
if "--community" in sys.argv:
    root = wait_for("Settings", "Community", "Pointer behavior")
    assert not matches(root, "Review local design"), "Obsolete Settings diagnostic is visible"
    def nav_center(label):
        nodes = matches(root, label)
        bounds = [tuple(map(int, re.findall(r"\d+", n.get("bounds", "")))) for n in nodes]
        valid = [b for b in bounds if len(b) == 4 and b[2] > b[0] and b[3] > b[1]]
        assert valid, label
        x1, y1, x2, y2 = max(valid, key=lambda b: b[3])
        return (x1 + x2) / 2
    assert nav_center("Customize") < nav_center("Community") < nav_center("Settings"), "Community tab order"
    tap(root, "Community")
    root = wait_for("Pointify", "Explore community", "Expand Community")
    tap(root, "Explore community")
    # Guests see Discover first; the account form is below the catalog.
    root = wait_for("Discover", "Search designs")
    for _ in range(6):
        if all(matches(root, label) for label in ("Email", "Password", "Continue with Google")):
            break
        candidates = [tuple(map(int, re.findall(r"\d+", node.get("bounds", ""))))
                      for node in root.iter("node") if node.get("package") == PACKAGE
                      and node.get("scrollable") == "true"]
        vertical = [b for b in candidates if len(b) == 4 and b[2] > b[0]
                    and b[3] - b[1] > b[2] - b[0]]
        assert vertical, "Community vertical scroll container missing"
        x1, y1, x2, y2 = max(vertical, key=lambda b: b[3] - b[1])
        x = (x1 + x2) // 2
        y = y1 + (y2 - y1) * 3 // 4
        adb("shell", "input", "swipe", str(x), str(y), str(x),
            str(y - (y2 - y1) // 5), "350")
        time.sleep(1)
        root = ui()
    root = wait_for("Email", "Password", "Continue with Google")
    assert not matches(root, "Open community gallery"), "Redundant gallery gate is visible"
    assert not matches(root, "Leave community"), "Redundant exit action is visible"
    assert not matches(root, "Back"), "Community top-level header should not have a back button"
    def top(label):
        bounds = [tuple(map(int, re.findall(r"\d+", node.get("bounds", ""))))
                  for node in matches(root, label)]
        return min(b[1] for b in bounds if len(b) == 4 and b[3] > b[1])
    assert top("Email") < top("Password") < top("Continue with Google"), "Email must precede Google"
    adb("shell", "input", "keyevent", "4")
    root = wait_for("Pointify", "Explore community")
    tap(root, "Settings")
    root = wait_for("Pointify", "App appearance", "Expand Settings")
    assert not matches(root, "Review local design"), "Obsolete Settings diagnostic is visible"
    print("Optimized Community Home stage, account entry, order and clean Settings passed.")
adb("shell", "am", "force-stop", PACKAGE)
launch()
assert adb("shell", "pidof", PACKAGE).strip()
crashes = adb("logcat", "-d", "-s", "AndroidRuntime:E")
assert not ("FATAL EXCEPTION" in crashes and PACKAGE in crashes), crashes
print("Optimized Preview smoke test passed: launch, navigation, settings and cold relaunch.")
