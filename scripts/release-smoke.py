"""Exercise the actual minified Preview APK using Android's shell UI automation.
No app instrumentation dependencies are linked into this test.
Run only against the disposable CI emulator.
"""
import re
import subprocess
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

def dismiss_pixel_launcher_anr(root):
    titles = list(root.iter("node"))
    if not any(n.get("package") == "android"
               and n.get("resource-id") == "android:id/alertTitle"
               and n.get("text") == "Pixel Launcher isn't responding" for n in titles):
        return False
    close = next((n for n in titles if n.get("package") == "android"
                  and n.get("resource-id") == "android:id/aerr_close"), None)
    if close is None:
        return False
    bounds = tuple(map(int, re.findall(r"\d+", close.get("bounds", ""))))
    if len(bounds) != 4 or bounds[2] <= bounds[0] or bounds[3] <= bounds[1]:
        return False
    print("Recovered one unrelated stock Pixel Launcher ANR; retrying normal Pointify checks")
    adb("shell", "input", "tap", str((bounds[0] + bounds[2]) // 2),
        str((bounds[1] + bounds[3]) // 2))
    return True

def wait_for(*labels):
    recovered_launcher = False
    for _ in range(12):
        try:
            root = ui()
            if not recovered_launcher and dismiss_pixel_launcher_anr(root):
                recovered_launcher = True
                adb("shell", "am", "start", "-W", "-n", ACTIVITY)
                continue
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

def bottom_match_bounds(root, label):
    bounds = [
        tuple(map(int, re.findall(r"\d+", n.get("bounds", ""))))
        for n in matches(root, label)
    ]
    valid = [b for b in bounds if len(b) == 4 and b[2] > b[0] and b[3] > b[1]]
    return max(valid, key=lambda b: b[3], default=None)

def tap(root, label):
    bounds = bottom_match_bounds(root, label)
    assert bounds, label
    x1, y1, x2, y2 = bounds
    adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))

def settings_in_navigation(root):
    # The fifth Community item can leave Settings clipped on compact screens.
    # Scroll the actual nav row; reaching Settings is still required.
    for _ in range(3):
        if bottom_match_bounds(root, "Settings"):
            return root
        bounds = [
            b for name in ("Home", "Pointers", "Customize", "Community")
            if (b := bottom_match_bounds(root, name)) is not None
        ]
        if len(bounds) < 2:
            break
        left, right = min(bounds, key=lambda b: b[0]), max(bounds, key=lambda b: b[2])
        y = (right[1] + right[3]) // 2
        if not left[1] <= y <= left[3] or right[2] - left[0] < 32:
            break
        adb("shell", "input", "swipe", str(right[2] - 4), str(y),
            str(left[0] + 4), str(y), "350")
        root = ui()
    return wait_for("Settings")

def reveal_earlier(root, label):
    for _ in range(4):
        if bottom_match_bounds(root, label):
            return root
        scrolls = [
            node for node in root.iter("node")
            if node.get("class") == "android.widget.ScrollView"
        ]
        assert scrolls, f"No vertical viewport while looking for {label}"
        left, top, right, bottom = map(int, re.findall(r"\d+", scrolls[0].get("bounds", "")))
        x = left + max(8, (right - left) // 50)
        inset = (bottom - top) // 5
        adb("shell", "input", "swipe", str(x), str(top + inset),
            str(x), str(bottom - inset), "500")
        root = ui()
    return wait_for(label)

def requested_permissions(package_dump):
    for index, line in enumerate(package_dump.splitlines()):
        if line.strip() == "requested permissions:":
            section_indent = len(line) - len(line.lstrip())
            permissions = set()
            for item in package_dump.splitlines()[index + 1:]:
                if not item.strip() or len(item) - len(item.lstrip()) <= section_indent:
                    break
                permissions.add(item.strip())
            return permissions
    return set()

def launch():
    result = adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    assert "Status: ok" in result, result
    return settings_in_navigation(wait_for("Pointify", "Customize"))

# Verify the installed optimized APK even on generic emulators that cannot
# enter the firmware-gated Samsung scaling path. Check declaration, not grant.
permissions = requested_permissions(adb("shell", "dumpsys", "package", PACKAGE))
assert "android.permission.POST_NOTIFICATIONS" in permissions, (
    "Optimized Preview APK lacks the DeX notification permission"
)

adb("logcat", "-c")
root = launch()
tap(root, "Settings")
root = wait_for("App appearance", "Keep my pointer after restart")
tap(root, "App appearance")
# The overview link now opens Settings at the appearance section, not its top.
root = wait_for("Settings", "Theme")
tap(root, "Back")
# Back restores the overview scroll. On narrow screens its Settings heading can be above view.
root = reveal_earlier(wait_for("Pointify", "App appearance"), "Expand Settings")
tap(root, "Expand Settings")
# Normal expansion keeps the detail scroll; explicitly scroll up to check the first panel.
reveal_earlier(wait_for("Settings", "Theme"), "Pointer behavior")
wait_for("Settings", "Pointer behavior")
adb("shell", "am", "force-stop", PACKAGE)
launch()
assert adb("shell", "pidof", PACKAGE).strip()
crashes = adb("logcat", "-d", "-s", "AndroidRuntime:E")
assert not ("FATAL EXCEPTION" in crashes and PACKAGE in crashes), crashes
print("Optimized Preview smoke test passed: launch, navigation, settings and cold relaunch.")
