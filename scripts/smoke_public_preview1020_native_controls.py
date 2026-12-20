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


def color(label_text, hex_value):
    tap((label_text,), directions=("down",) * 6)
    fields = find((), node_type="EditText")
    if not fields:
        adb("shell", "input", "swipe", "535", "1260", "535", "680", "460")
        fields = find((), node_type="EditText")
    if not fields:
        raise RuntimeError("Exact HEX editor was not visible.")
    # The native editor lays out HEX above its RGB row. Do not edit an R/G/B channel.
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




# Only the three approved native vector recipes; default names never become
# public titles. No profile import, direct writes or hidden resource endpoints.
RECIPES = (
    ("Mint Frame", "Classic arrow", "222B30", "86C8AB", 34, 2.4, 18, 10),
    ("Amber Cut", "Diamond", "DFA84C", "593616", 36, 2.6, 50, 50),
    ("Ivory Tide", "Studio arrow", "FFF3D8", "223968", 34, 2.2, 16, 12),
)



def displayed_slider(label_value, unit):
    for move in (None, "down", "down", "down", "down", "down"):
        if move:
            swipe(move)
        discovered = nodes()
        sliders = [n for n in discovered if n.get("package") == PACKAGE
                   and n.get("class", "").endswith("SeekBar") and label_value in label(n)]
        labels = [n for n in discovered if n.get("text") == label_value and n not in sliders]
        if len(sliders) != 1 or len(labels) != 1:
            continue
        target = sliders[0]
        heading_y = center(labels[0])[1]
        val = [n.get("text","") for n in discovered if n.get("package") == PACKAGE
               and re.fullmatch(unit, n.get("text","")) and abs(center(n)[1] - heading_y) < 16]
        if len(val) != 1:
            continue
        return target, float(val[0].removesuffix("%"))
    raise RuntimeError("Required recipe slider and displayed value were not uniquely verified: " + label_value)


def set_recipe_slider(name, goal, unit, tolerance):
    target, got = displayed_slider(name, unit)
    left, _, right, _ = bounds(target)
    y = center(target)[1]
    lo, hi = left + 2, right - 2
    for _ in range(12):
        if abs(got - goal) <= tolerance:
            return
        if lo > hi:
            break
        at = (lo + hi) // 2
        touch(at, y)
        nxt, got = displayed_slider(name, unit)
        if abs(center(nxt)[1] - y) > 3:
            raise RuntimeError("Recipe slider moved while setting its value.")
        if got < goal:
            lo = at + 1
        else:
            hi = at - 1
    raise RuntimeError("The exact approved local vector setting was not visible: " + name)



def create_and_confirm(recipe):
    name, shape, fill, outline, size, stroke, hot_x, hot_y = recipe
    if recipe not in RECIPES:
        raise RuntimeError("Unapproved recipe.")
    adb("shell", "am", "force-stop", PACKAGE, )
    launch()
    open_full_library()
    if find((name,)):
        raise RuntimeError("A matching saved recipe already exists; refusing duplicate creation.")
    tap(("Edit new cursor",), directions=("down",) * 4)
    tap((shape,), directions=("down",) * 6)
    color("Fill", fill)
    color("Outline", outline)
    set_recipe_slider("Outline width", stroke, r"[0-4]\.[0-9]", .01)
    set_recipe_slider("Size", size, r"[0-9]{1,2}", .01)
    set_recipe_slider("Horizontal", hot_x, r"[0-9]{1,2}%", .01)
    set_recipe_slider("Vertical", hot_y, r"[0-9]{1,2}%", .01)

    for move in ("up",) * 7:
        if find(("Save", "More design actions")):
            break
        swipe(move)
    if find(("Save",)):
        tap(("Save",))
    else:
        tap(("More design actions",))
        tap(("Save as New Design",))
    locate(("Save your design",))
    print(f"Exact displayed recipe settings verified before save: {name}.", flush=True)
    tap((), node_type="EditText")
    adb("shell", "input", "text", name.replace(" ", "%s"))
    locate((name,), node_type="EditText")
    if re.search(r"(?m)^\s*mInputShown=true\b", adb("shell", "dumpsys", "input_method")):
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
    locate(("Save your design",))
    locate((name,), node_type="EditText")
    tap(("Save",))
    for _ in range(5):
        tree = nodes()
        if tree and not any(n.get("package") == PACKAGE and "Save your design" in label(n) for n in tree):
            break
    else:
        raise RuntimeError("Native Save dialog did not close after submitting the exact name.")
    print("Exact local vector persisted through the native Save dialog.", flush=True)
    tap(("Share",))
    observe_native_share()
    print("Read-only observation complete. Never tapped Share to Community.", flush=True)


def launch():
    adb("shell", "monkey", "-p", PACKAGE, "-c", "android.intent.category.LAUNCHER", "1")
    time.sleep(2)

def observe_native_share():
    target = "/data/local/tmp/pointify-offline-share-menu.xml"
    for _ in range(4):
        adb("shell", "uiautomator", "dump", "--compressed", target)
        try:
            tree = ET.fromstring(adb("shell", "cat", target))
        finally:
            adb("shell", "rm", "-f", target)
        matches = [n for n in tree.iter("node") if n.get("package") == PACKAGE
                   and "Share to Community" in label(n)]
        if not matches:
            continue
        parents = {child: p for p in tree.iter() for child in p}
        print(f"exact_native_share_caption_count={len(matches)}", flush=True)
        for n in matches:
            chain = []
            for _ in range(4):
                if n is None or n.get("package") != PACKAGE:
                    break
                chain.append((n.get("class"), n.get("enabled"), n.get("clickable"), bounds(n)))
                n = parents.get(n)
            print(f"native_share_action_chain={chain}", flush=True)
        return
    print("exact_native_share_caption_count=0", flush=True)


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
    create_and_confirm(RECIPES[0])

if __name__ == "__main__":
    try:
        main(sys.argv[1])
    except Exception as error:
        print(str(error) if isinstance(error, RuntimeError) else "Offline capability smoke stopped.",
              file=sys.stderr)
        sys.exit(1)
