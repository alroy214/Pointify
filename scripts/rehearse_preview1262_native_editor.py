"""Offline, unprivileged UI rehearsal for the exact installed Android Preview."""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.alroy.pointify.preview"
BOUNDS = re.compile(r"\[(\d+),(\d+)]\[(\d+),(\d+)]")


def adb(*args):
    return subprocess.check_output(("adb", *args), stderr=subprocess.PIPE, timeout=25).decode(errors="replace")


def touch(x, y):
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(.35)


def nodes():
    target = "/sdcard/pointify-rehearsal.xml"
    for _ in range(3):
        try:
            adb("shell", "uiautomator", "dump", "--compressed", target)
            raw = adb("shell", "cat", target)
            return list(ET.fromstring(raw).iter("node"))
        except (ET.ParseError, subprocess.SubprocessError):
            time.sleep(.3)
    return []


def label(node):
    return tuple(node.get(key, "") for key in ("text", "content-desc", "resource-id"))


def bounds(node):
    m = BOUNDS.fullmatch(node.get("bounds", ""))
    return tuple(map(int, m.groups())) if m else (0, 0, 0, 0)


def center(node):
    x1, y1, x2, y2 = bounds(node)
    return (x1 + x2) // 2, (y1 + y2) // 2


def find(values, *, node_type=None):
    choices = []
    for node in nodes():
        if (node.get("package") != PACKAGE or node.get("enabled") != "true"
                or (node_type is not None and not node.get("class", "").endswith(node_type))):
            continue
        if values and not any(a.lower() == w.lower() or a.lower().startswith(w.lower() + ",")
                              for w in values for a in label(node)):
            continue
        if center(node) != (0, 0):
            choices.append(node)
    return choices


def swipe(direction, *, x=530):
    a, b = (1550, 540) if direction == "down" else (500, 1530)
    adb("shell", "input", "swipe", str(x), str(a), str(x), str(b), "540")
    time.sleep(.25)


def locate(values, *, node_type=None, directions=()):
    for move in (None, *directions):
        if move:
            swipe(move)
        options = find(values, node_type=node_type)
        if options:
            return options[-1]
    raise RuntimeError("Expected local UI control unavailable: " + ", ".join(values or (node_type,)))


def tap(values, **kw):
    touch(*center(locate(values, **kw)))


def open_full_library():
    # A single Pointers tap only selects the matching Home section. The app
    # opens full Library on an intentional hold/double-click of its nav tab.
    options = find(("Pointers",))
    if not options:
        raise RuntimeError("Pointers navigation tab unavailable.")
    target = max(options, key=lambda node: center(node)[1])
    x, y = center(target)
    adb("shell", "input", "swipe", str(x), str(y), str(x), str(y), "760")
    time.sleep(.8)


def color(label_text, hex_value):
    tap((label_text,), directions=("down",) * 6)
    fields = find((), node_type="EditText")
    if not fields:
        adb("shell", "input", "swipe", "535", "1260", "535", "680", "460")
        fields = find((), node_type="EditText")
    if not fields:
        raise RuntimeError("Exact HEX editor was not visible.")
    # Preview 1262 lays out HEX above its RGB row. Do not edit an R/G/B channel.
    field = min(fields, key=lambda node: center(node)[1])
    touch(*center(field))
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
    adb("shell", "input", "keyevent", *(["KEYCODE_DEL"] * 10))
    adb("shell", "input", "text", hex_value)
    if not find((hex_value,), node_type="EditText"):
        raise RuntimeError("Expected exact native HEX input was not observed.")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    tap(("Apply color",))
    time.sleep(.25)


def main(apk):
    adb("shell", "wm", "size", "1080x1920")
    adb("shell", "wm", "density", "320")
    adb("shell", "cmd", "connectivity", "airplane-mode", "enable")
    adb("shell", "svc", "wifi", "disable")
    adb("shell", "svc", "data", "disable")
    if adb("shell", "settings", "get", "global", "airplane_mode_on").strip() != "1":
        raise RuntimeError("Emulator offline guard did not engage.")
    adb("install", apk)
    apk_state = adb("shell", "dumpsys", "package", PACKAGE)
    if not re.search(r"(?m)^\s*versionName=.*1262(?:\s|$)", apk_state):
        raise RuntimeError("Installed package version did not confirm Preview 1262.")
    adb("shell", "monkey", "-p", PACKAGE, "-c", "android.intent.category.LAUNCHER", "1")
    time.sleep(2)
    print("Pinned Preview 1262 installed and opened; emulator network disabled.", flush=True)
    open_full_library()
    tap(("Edit new cursor",), directions=("down",) * 4)
    tap(("Diamond",), directions=("down",) * 6)
    print("Native Edit new cursor opened and Diamond selected (no import).", flush=True)
    color("Fill", "DFA84C")
    color("Outline", "593616")
    print("Amber Cut native palette set.", flush=True)
    for direction in ("up",) * 7:
        if find(("Save", "More design actions")):
            break
        swipe(direction)
    if find(("Save",)):
        tap(("Save",))
    else:
        tap(("More design actions",))
        tap(("Save as New Design",))
    locate(("Save your design",))
    tap((), node_type="EditText")
    adb("shell", "input", "text", "Amber%sCut")
    tap(("Save",))
    time.sleep(.7)
    if find(("Save your design",)):
        raise RuntimeError("Save dialog did not close.")
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "monkey", "-p", PACKAGE, "-c", "android.intent.category.LAUNCHER", "1")
    time.sleep(1)
    open_full_library()
    locate(("Amber Cut",), directions=("down",) * 5)
    print("Verified Amber Cut named local design remains in Library after force-stop/relaunch. No account or publication action.", flush=True)


if __name__ == "__main__":
    try:
        main(sys.argv[1])
    except Exception as error:
        # No complete UI dump, screenshots, IDs, device logs or account details.
        print(str(error) if isinstance(error, RuntimeError) else "Local UI rehearsal stopped before verification.",
              file=sys.stderr)
        sys.exit(1)
