"""Offline UI-only account and native-editor smoke for configured Preview 1020."""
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
    if not re.search(r"(?m)^\s*versionName=.*1020(?:\s|$)", apk_state):
        raise RuntimeError("Installed package version did not confirm Preview 1020.")
    adb("shell", "monkey", "-p", PACKAGE, "-c", "android.intent.category.LAUNCHER", "1")
    time.sleep(2)
    print("Exact Preview 1020 installed and opened on the offline emulator.", flush=True)
    account = find(("You", "Account"))
    if not account:
        raise RuntimeError("Account entry was absent.")
    touch(*center(max(account, key=lambda n: center(n)[1])))
    locate(("Email",))
    locate(("Password",))

    def show(phase):
        current = [n for n in nodes() if n.get("package") == PACKAGE]
        fields = [n for n in current if n.get("class", "").endswith("EditText")]
        submits = [n for n in current if "Sign in" in label(n)]
        print(f"{phase}: fields={len(fields)} sign_in_labels={len(submits)}", flush=True)
        for kind, selected in (("field", fields), ("sign_in_label", submits)):
            for n in selected:
                print(f"{phase}: {kind} class={n.get('class')} enabled={n.get('enabled')} "
                      f"clickable={n.get('clickable')} password={n.get('password')} bounds={bounds(n)}",
                      flush=True)
        buttons = [n for n in current if n.get("class", "").endswith("Button")
                   and any(x in label(n) for x in ("Sign in", "Email", "Password"))]
        print(f"{phase}: exact_button_labels={len(buttons)}", flush=True)
        return fields

    fields = show("empty")
    if len(fields) != 2:
        raise RuntimeError("Expected exactly two displayed empty native fields.")
    # Entire runner is offline; only synthetic text proves enabled-state transition.
    fields.sort(key=lambda n: center(n)[1])
    touch(*center(fields[0]))
    adb("shell", "input", "text", "offline-probe@example.invalid")
    touch(*center(fields[1]))
    adb("shell", "input", "text", "OfflineProbeOnly11!")
    show("synthetic_required_fields")
    if re.search(r"(?m)^\s*mInputShown=true\b", adb("shell", "dumpsys", "input_method")):
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        show("synthetic_ime_closed")
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "pm", "clear", PACKAGE)
    print("No native submit action executed; offline synthetic inputs cleared.", flush=True)


if __name__ == "__main__":
    try:
        main(sys.argv[1])
    except Exception as error:
        print(str(error) if isinstance(error, RuntimeError) else "Offline capability smoke stopped.",
              file=sys.stderr)
        sys.exit(1)
