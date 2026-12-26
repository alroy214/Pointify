"""Exercise the actual minified Preview APK using Android's shell UI automation.
No app instrumentation dependencies are linked into this test.
Run only against the disposable CI emulator.
"""
import hashlib
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from zipfile import ZipFile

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

class LauncherRecovery:
    def __init__(self):
        self.recovered_launcher = False
        self.restored_settings = False

def wait_for(*labels, restore_settings_after_launcher=False, recovery=None, phase="normal"):
    # Only initial launch through the first Settings check shares a recovery.
    if recovery is None:
        recovery = LauncherRecovery()
    for _ in range(12):
        try:
            root = ui()
            if not recovery.recovered_launcher and dismiss_pixel_launcher_anr(root):
                recovery.recovered_launcher = True
                print(f"Confirmed launcher ANR during {phase}")
                adb("shell", "am", "start", "-W", "-n", ACTIVITY)
                continue
            if all(matches(root, label) for label in labels):
                return root
            if (restore_settings_after_launcher and recovery.recovered_launcher
                    and not recovery.restored_settings
                    and not any(n.get("package") == "android"
                                and n.get("resource-id") == "android:id/alertTitle"
                                for n in root.iter("node"))
                    and navigation_tab_selected(root, "Home")
                    and bottom_match_bounds(root, "Settings")):
                # The stock launcher recovery may relaunch Pointify on Home, losing the
                # pending Settings tap. Restore that one navigation action, never an
                # ordinary failed Settings tap, and require the original content.
                recovery.restored_settings = True
                print("Restoring Settings navigation after confirmed launcher ANR")
                tap(root, "Settings")
        except (ET.ParseError, subprocess.SubprocessError):
            pass
        time.sleep(1)
    try:
        print("Last visible UI:", ET.tostring(ui(), encoding="unicode"))
    except (ET.ParseError, subprocess.SubprocessError):
        pass
    print(adb("logcat", "-d", "-s", "AndroidRuntime:E"))
    raise AssertionError("Optimized Preview UI did not show " + repr(labels))

def navigation_tab_selected(root, label):
    parents = {child: parent for parent in root.iter("node") for child in parent}
    for node in matches(root, label):
        while node is not None and node.get("package") == PACKAGE:
            if node.get("selected") == "true":
                return True
            node = parents.get(node)
    return False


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

def settings_in_navigation(root, recovery=None):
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
    return wait_for("Settings", recovery=recovery, phase="initial navigation")

def scroll_editor_to(root, label):
    # Android 31's emulator can render a much shorter editor viewport.
    # Scroll the actual Customize content, never the navigation row.
    for _ in range(5):
        if bottom_match_bounds(root, label):
            return root
        viewports = [
            tuple(map(int, re.findall(r"\d+", node.get("bounds", ""))))
            for node in root.iter("node")
            if node.get("class") == "android.widget.ScrollView" and node.get("package") == PACKAGE
        ]
        viewport = next((b for b in viewports if len(b) == 4 and b[3] - b[1] >= 100), None)
        if viewport is None:
            break
        left, top, right, bottom = viewport
        height = bottom - top
        x = left + max(12, (right - left) // 25)
        adb("shell", "input", "swipe", str(x), str(bottom - height // 5),
            str(x), str(top + height // 4), "450")
        root = ui()
    return wait_for(label)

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

def launch_failure_diagnostics():
    # This runner is about to stop the emulator. Preserve the native startup
    # state without changing whether the exact original launch passed.
    commands = (
        ("logcat", "-d", "-t", "400"),
        ("shell", "dumpsys", "activity", "lastanr"),
        ("shell", "dumpsys", "activity", "activities"),
        ("shell", "dumpsys", "window"),
    )
    sections = []
    for command in commands:
        try:
            result = subprocess.run(
                ["adb", *command], capture_output=True, text=True, timeout=8, check=False,
            )
            output = (result.stdout or "") + (result.stderr or "")
            if command[-1] == "window":
                output = "\n".join(line for line in output.splitlines() if any(
                    key in line for key in ("mCurrentFocus", "mFocusedApp", "mKeyguard", "mDreaming")
                ))
            sections.append(f"$ adb {' '.join(command)}\n{output[-40_000:]}")
        except (OSError, subprocess.SubprocessError) as error:
            sections.append(f"$ adb {' '.join(command)}\nDiagnostics unavailable: {error}")
    output = "\n\n".join(sections)
    try:
        destination = Path("test-results/optimized-launch-diagnostics.txt")
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_text(output)
    except OSError as error:
        print(f"Could not preserve startup diagnostics: {error}", flush=True)
        print(output, flush=True)


def launch(recovery=None):
    try:
        result = adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    except (OSError, subprocess.SubprocessError):
        launch_failure_diagnostics()
        raise
    if "Status: ok" not in result:
        launch_failure_diagnostics()
    assert "Status: ok" in result, result
    return settings_in_navigation(
        wait_for("Pointify", "Customize", recovery=recovery, phase="launch"), recovery=recovery
    )

# Verify the installed optimized APK even on generic emulators that cannot
# enter the firmware-gated Samsung scaling path. Check declaration, not grant.
permissions = requested_permissions(adb("shell", "dumpsys", "package", PACKAGE))
assert "android.permission.POST_NOTIFICATIONS" in permissions, (
    "Optimized Preview APK lacks the DeX notification permission"
)

# Check the same optimized build that is already installed by ci-emulator.sh.
with ZipFile("ci-apks/preview-release.apk") as apk:
    assert [n for n in apk.namelist() if n.startswith("assets/designer/free-text-v1.")] == [
        "assets/designer/free-text-v1.p95pack"
    ], "Preview has a missing, duplicate or Android-transformed local model asset"
    model = apk.read("assets/designer/free-text-v1.p95pack")
    assert len(model) == 1_558_746
    assert hashlib.sha256(model).hexdigest() == (
        "7f55206b963ff78160ed84204fa180f8671cb52198ec8b5bc4f0c59042552b0f"
    ), "Preview bundled the wrong offline cursor model"
adb("logcat", "-c")
initial_recovery = LauncherRecovery()
root = launch(recovery=initial_recovery)
tap(root, "Settings")
# The optional notification row can push one control out of a compact viewport.
# Verify both controls, but do not require them to be visible at the same time.
root = reveal_earlier(
    wait_for("App appearance", restore_settings_after_launcher=True,
             recovery=initial_recovery, phase="first Settings"),
    "Keep my pointer after restart",
)
root = scroll_editor_to(root, "App appearance")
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
root = launch()
tap(root, "Customize")
root = wait_for("Expand Customize")
tap(root, "Expand Customize")
root = scroll_editor_to(wait_for("Make it yours"), "AI Suggestion")
tap(root, "AI Suggestion")
root = wait_for("Describe your cursor", "Generate", "Free text")
assert not matches(root, "Choose shape"), "Preview opened manual tools instead of Basic text"
# Use the built-in vector prompt to exercise the same editable field without
# coupling lifecycle testing to whichever soft keyboard the emulator supplied.
prompt = "Red arrow"
root = scroll_editor_to(root, prompt)
tap(root, prompt)
root = wait_for("Generate", prompt)
assert any(n.get("class") == "android.widget.EditText" and n.get("text") == prompt
           for n in matches(root, prompt)), "Suggestion did not populate the Designer field"
pid = adb("shell", "pidof", PACKAGE).strip()
assert pid, "Pointify stopped before minimization"
adb("shell", "input", "keyevent", "KEYCODE_HOME")
for _ in range(20):
    background = ui()
    if not any(n.get("package") == PACKAGE for n in background.iter("node")):
        break
    time.sleep(0.25)
else:
    raise AssertionError("Home did not background Pointify")
assert "Status: ok" in adb("shell", "am", "start", "-W", "-n", ACTIVITY)
root = wait_for("Generate", prompt)
assert adb("shell", "pidof", PACKAGE).strip() == pid, "Return started a new process"
assert any(n.get("class") == "android.widget.EditText" and n.get("text") == prompt
           for n in matches(root, prompt)), "Designer did not restore the exact editable prompt"
assert not matches(root, "Use design"), "Resuming must not submit the prompt"
tap(root, "Generate")
wait_for("Use design")
assert adb("shell", "pidof", PACKAGE).strip()
crashes = adb("logcat", "-d", "-s", "AndroidRuntime:E")
assert not ("FATAL EXCEPTION" in crashes and PACKAGE in crashes), crashes
print("Optimized Preview smoke test passed: launch, navigation, settings, cold relaunch, Basic draft resume, and local Basic generation.")
"""Exercise the actual minified Preview APK using Android's shell UI automation.
No app instrumentation dependencies are linked into this test.
Run only against the disposable CI emulator.
"""
import hashlib
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from zipfile import ZipFile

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

def wait_for(*labels, restore_settings_after_launcher=False):
    recovered_launcher = False
    restored_settings = False
    for _ in range(12):
        try:
            root = ui()
            if not recovered_launcher and dismiss_pixel_launcher_anr(root):
                recovered_launcher = True
                adb("shell", "am", "start", "-W", "-n", ACTIVITY)
                continue
            if all(matches(root, label) for label in labels):
                return root
            if (restore_settings_after_launcher and recovered_launcher and not restored_settings
                    and navigation_tab_selected(root, "Home")
                    and bottom_match_bounds(root, "Settings")):
                # The stock launcher recovery may relaunch Pointify on Home, losing the
                # pending Settings tap. Restore that one navigation action, never an
                # ordinary failed Settings tap, and require the original content.
                restored_settings = True
                print("Restoring Settings navigation after confirmed launcher ANR")
                tap(root, "Settings")
        except (ET.ParseError, subprocess.SubprocessError):
            pass
        time.sleep(1)
    try:
        print("Last visible UI:", ET.tostring(ui(), encoding="unicode"))
    except (ET.ParseError, subprocess.SubprocessError):
        pass
    print(adb("logcat", "-d", "-s", "AndroidRuntime:E"))
    raise AssertionError("Optimized Preview UI did not show " + repr(labels))

def navigation_tab_selected(root, label):
    parents = {child: parent for parent in root.iter("node") for child in parent}
    for node in matches(root, label):
        while node is not None and node.get("package") == PACKAGE:
            if node.get("selected") == "true":
                return True
            node = parents.get(node)
    return False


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

def scroll_editor_to(root, label):
    # Android 31's emulator can render a much shorter editor viewport.
    # Scroll the actual Customize content, never the navigation row.
    for _ in range(5):
        if bottom_match_bounds(root, label):
            return root
        viewports = [
            tuple(map(int, re.findall(r"\d+", node.get("bounds", ""))))
            for node in root.iter("node")
            if node.get("class") == "android.widget.ScrollView" and node.get("package") == PACKAGE
        ]
        viewport = next((b for b in viewports if len(b) == 4 and b[3] - b[1] >= 100), None)
        if viewport is None:
            break
        left, top, right, bottom = viewport
        height = bottom - top
        x = left + max(12, (right - left) // 25)
        adb("shell", "input", "swipe", str(x), str(bottom - height // 5),
            str(x), str(top + height // 4), "450")
        root = ui()
    return wait_for(label)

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

def launch_failure_diagnostics():
    # This runner is about to stop the emulator. Preserve the native startup
    # state without changing whether the exact original launch passed.
    commands = (
        ("logcat", "-d", "-t", "400"),
        ("shell", "dumpsys", "activity", "lastanr"),
        ("shell", "dumpsys", "activity", "activities"),
        ("shell", "dumpsys", "window"),
    )
    sections = []
    for command in commands:
        try:
            result = subprocess.run(
                ["adb", *command], capture_output=True, text=True, timeout=8, check=False,
            )
            output = (result.stdout or "") + (result.stderr or "")
            if command[-1] == "window":
                output = "\n".join(line for line in output.splitlines() if any(
                    key in line for key in ("mCurrentFocus", "mFocusedApp", "mKeyguard", "mDreaming")
                ))
            sections.append(f"$ adb {' '.join(command)}\n{output[-40_000:]}")
        except (OSError, subprocess.SubprocessError) as error:
            sections.append(f"$ adb {' '.join(command)}\nDiagnostics unavailable: {error}")
    output = "\n\n".join(sections)
    try:
        destination = Path("test-results/optimized-launch-diagnostics.txt")
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_text(output)
    except OSError as error:
        print(f"Could not preserve startup diagnostics: {error}", flush=True)
        print(output, flush=True)


def launch():
    try:
        result = adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    except (OSError, subprocess.SubprocessError):
        launch_failure_diagnostics()
        raise
    if "Status: ok" not in result:
        launch_failure_diagnostics()
    assert "Status: ok" in result, result
    return settings_in_navigation(wait_for("Pointify", "Customize"))

# Verify the installed optimized APK even on generic emulators that cannot
# enter the firmware-gated Samsung scaling path. Check declaration, not grant.
permissions = requested_permissions(adb("shell", "dumpsys", "package", PACKAGE))
assert "android.permission.POST_NOTIFICATIONS" in permissions, (
    "Optimized Preview APK lacks the DeX notification permission"
)

# Check the same optimized build that is already installed by ci-emulator.sh.
with ZipFile("ci-apks/preview-release.apk") as apk:
    assert [n for n in apk.namelist() if n.startswith("assets/designer/free-text-v1.")] == [
        "assets/designer/free-text-v1.p95pack"
    ], "Preview has a missing, duplicate or Android-transformed local model asset"
    model = apk.read("assets/designer/free-text-v1.p95pack")
    assert len(model) == 1_558_746
    assert hashlib.sha256(model).hexdigest() == (
        "7f55206b963ff78160ed84204fa180f8671cb52198ec8b5bc4f0c59042552b0f"
    ), "Preview bundled the wrong offline cursor model"
adb("logcat", "-c")
root = launch()
tap(root, "Settings")
# The optional notification row can push one control out of a compact viewport.
# Verify both controls, but do not require them to be visible at the same time.
root = reveal_earlier(
    wait_for("App appearance", restore_settings_after_launcher=True),
    "Keep my pointer after restart",
)
root = scroll_editor_to(root, "App appearance")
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
root = launch()
tap(root, "Customize")
root = wait_for("Expand Customize")
tap(root, "Expand Customize")
root = scroll_editor_to(wait_for("Make it yours"), "AI Suggestion")
tap(root, "AI Suggestion")
root = wait_for("Describe your cursor", "Generate", "Free text")
assert not matches(root, "Choose shape"), "Preview opened manual tools instead of Basic text"
# Use the built-in vector prompt to exercise the same editable field without
# coupling lifecycle testing to whichever soft keyboard the emulator supplied.
prompt = "Red arrow"
root = scroll_editor_to(root, prompt)
tap(root, prompt)
root = wait_for("Generate", prompt)
assert any(n.get("class") == "android.widget.EditText" and n.get("text") == prompt
           for n in matches(root, prompt)), "Suggestion did not populate the Designer field"
pid = adb("shell", "pidof", PACKAGE).strip()
assert pid, "Pointify stopped before minimization"
adb("shell", "input", "keyevent", "KEYCODE_HOME")
for _ in range(20):
    background = ui()
    if not any(n.get("package") == PACKAGE for n in background.iter("node")):
        break
    time.sleep(0.25)
else:
    raise AssertionError("Home did not background Pointify")
assert "Status: ok" in adb("shell", "am", "start", "-W", "-n", ACTIVITY)
root = wait_for("Generate", prompt)
assert adb("shell", "pidof", PACKAGE).strip() == pid, "Return started a new process"
assert any(n.get("class") == "android.widget.EditText" and n.get("text") == prompt
           for n in matches(root, prompt)), "Designer did not restore the exact editable prompt"
assert not matches(root, "Use design"), "Resuming must not submit the prompt"
tap(root, "Generate")
wait_for("Use design")
assert adb("shell", "pidof", PACKAGE).strip()
crashes = adb("logcat", "-d", "-s", "AndroidRuntime:E")
assert not ("FATAL EXCEPTION" in crashes and PACKAGE in crashes), crashes
print("Optimized Preview smoke test passed: launch, navigation, settings, cold relaunch, Basic draft resume, and local Basic generation.")
