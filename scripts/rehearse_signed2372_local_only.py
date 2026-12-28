"""Stage 1 only: exact signed Preview 2372, native local vector save/reopen.

Inert until a separately reviewed, disposable hosted emulator invokes --run-offline.
No account sign-in, network, Share, Publish, release creation, private-file access,
root, instrumentation, screenshot upload or Firebase/GitHub mutation. The fixture
must NEVER be used as the candidate for a public publication.
"""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.alroy.pointify.preview"
SOURCE = "08ebbc47b6254bc463378878641e4b764d94d994"
APK_SHA = "0305db53bd90e4692b46b91d273cfc37d65749789fa72405d4de8b1c9204487f"
CERT_SHA = "5ed9ec9592fec30042bae9b576120d7052b0acdf487f5d33d40b97830fe440fa"
APK_BYTES = 6441713
TITLE = "Offline QA 2372"
SHAPE, FILL, OUTLINE = "Diamond", "DFA84C", "593616"
GEOMETRY = (("Outline width", 3.0, r"[0-4]\.[0-9](?:\s*dp)?"),
            ("Size", 38.0, r"[0-9]{1,2}(?:\s*dp)?"),
            ("Transparency", 0.0, r"[0-9]{1,3}%"),
            ("Horizontal", 50.0, r"[0-9]{1,3}%"),
            ("Vertical", 50.0, r"[0-9]{1,3}%"))
BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
SERIAL = None


class Stop(RuntimeError):
    pass


def require(condition, reason):
    if not condition:
        raise Stop(reason)


def command(args, *, check=True, timeout=30):
    result = subprocess.run(args, capture_output=True, text=True, timeout=timeout)
    if check and result.returncode:
        raise Stop("command-failed")
    return result.stdout, result.returncode


def adb(*args):
    require(SERIAL is not None, "single-emulator-unconfirmed")
    return command(("adb", "-s", SERIAL, *args))[0]


def offline():
    require(adb("shell", "settings", "get", "global", "airplane_mode_on").strip() == "1",
            "airplane-mode-not-on")
    require(adb("shell", "settings", "get", "global", "wifi_on").strip() == "0",
            "wifi-not-off")
    require(adb("shell", "settings", "get", "global", "mobile_data").strip() == "0",
            "data-not-off")
    require(not adb("shell", "ip", "route", "show", "default").strip(),
            "default-network-route-present")


def verify_apk(apk, apksigner):
    require(apk.is_file() and apk.stat().st_size == APK_BYTES, "apk-size")
    require(hashlib.sha256(apk.read_bytes()).hexdigest() == APK_SHA, "apk-digest")
    certs, _ = command((apksigner, "verify", "--print-certs", str(apk)), timeout=60)
    actual = re.findall(r"(?m)^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$", certs)
    require([value.lower() for value in actual] == [CERT_SHA], "apk-signing-certificate")


def tags(node):
    values = []
    for key in ("text", "content-desc", "resource-id"):
        raw = node.get(key, "")
        if raw:
            values.append(raw)
            values.extend(part.strip() for part in raw.split(","))
    return set(values)


def box(node):
    match = BOUNDS.fullmatch(node.get("bounds", ""))
    if match is None:
        return None
    l, t, r, b = map(int, match.groups())
    return (l, t, r, b) if 0 <= l < r <= 1080 and 0 <= t < b <= 1920 else None


def native(root):
    return [node for node in root.iter("node") if node.get("package") == PACKAGE and box(node)]


def find(root, caption):
    return [node for node in native(root) if caption in tags(node)]


def parent_map(root):
    return {child: parent for parent in root.iter() for child in parent}


def action(root, caption):
    parents = parent_map(root)
    candidates = set()
    for node in find(root, caption):
        for _ in range(4):
            if node is None or node.get("package") != PACKAGE:
                break
            if node.get("clickable") == "true" and node.get("enabled") == "true" and box(node):
                candidates.add(node)
                break
            node = parents.get(node)
    require(len(candidates) <= 1, "ambiguous-action-" + caption)
    return next(iter(candidates), None)


def body():
    offline()
    adb("shell", "uiautomator", "dump", "--compressed", "/sdcard/stage1-local.xml")
    raw = adb("shell", "cat", "/sdcard/stage1-local.xml")
    require(len(raw) <= 512000, "ui-tree-size")
    root = ET.fromstring(raw)
    require(native(root), "pointify-ui-unconfirmed")
    return root


def observe(predicate, reason, seconds=25):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        try:
            result = predicate(body())
            if result is not None:
                return result
        except ET.ParseError:
            pass
        time.sleep(.35)
    raise Stop(reason)


def touch(node, *, long=False):
    l, t, r, b = box(node)
    x, y = str((l + r) // 2), str((t + b) // 2)
    offline()
    if long:
        adb("shell", "input", "swipe", x, y, x, y, "760")
    else:
        adb("shell", "input", "tap", x, y)
    time.sleep(.4)


def scroll(direction):
    # The exact editor detail Column starts after the 16dp horizontal padding.
    start, end = (1420, 910) if direction == "down" else (910, 1420)
    offline()
    adb("shell", "input", "swipe", "20", str(start), "20", str(end), "420")
    time.sleep(.4)


def locate(predicate, reason):
    for move in (None,) + ("down",) * 7 + ("up",) * 12 + ("down",) * 7:
        if move:
            scroll(move)
        result = predicate(body())
        if result is not None:
            return result
    raise Stop(reason)


def tap_caption(caption):
    touch(locate(lambda root: action(root, caption), "control-" + caption))


def field(root):
    matches = [n for n in native(root) if n.get("class") == "android.widget.EditText"
               and n.get("enabled") == "true"]
    require(len(matches) <= 1, "ambiguous-edit-field")
    return matches[0] if matches else None


def enter_text(node, value):
    touch(node)
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
    adb("shell", "input", "keyevent", *(["KEYCODE_DEL"] * 60))
    adb("shell", "input", "text", value.replace(" ", "%s"))


def color_value(root, caption, hex_value):
    node = action(root, caption)
    if node is None:
        return None
    observed = set().union(*(tags(child) for child in node.iter("node")))
    return True if "#" + hex_value in observed else None


def set_color(caption, hex_value):
    tap_caption(caption)
    # Exact source supplies HEX, RGB fields. Select the native HEX field by
    # label/root membership rather than an unlabeled edit box.
    root = body()
    edits = [n for n in native(root) if n.get("class") == "android.widget.EditText"]
    matches = [n for n in edits if any(re.fullmatch(r"#?[0-9A-Fa-f]{6}", v) for v in tags(n))]
    require(len(matches) == 1, "hex-field-unconfirmed")
    enter_text(matches[0], hex_value)
    require(any(hex_value in tags(n) or "#" + hex_value in tags(n) for n in native(body())),
            "hex-input-unconfirmed")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    touch(observe(lambda tree: action(tree, "Apply color"), "apply-color-unavailable"))
    locate(lambda tree: color_value(tree, caption, hex_value), "color-readback-" + caption)


def geometry(root, caption, pattern):
    caps = [n for n in find(root, caption) if n.get("class") == "android.widget.TextView"
            and n.get("text") == caption]
    bars = [n for n in find(root, caption) if n.get("class") == "android.widget.SeekBar"
            and n.get("enabled") == "true"]
    require(len(caps) <= 1 and len(bars) <= 1, "ambiguous-slider-" + caption)
    if len(caps) != 1 or len(bars) != 1:
        return None
    cl, ct, cr, cb = box(caps[0])
    l, t, r, b = box(bars[0])
    if r-l < 200 or b-t < 64 or not (-8 <= t-cb <= 180 and l-16 <= cl and cr <= r+16):
        return None
    values = []
    for n in native(root):
        text = n.get("text", "")
        if n.get("class") != "android.widget.TextView" or not re.fullmatch(pattern, text):
            continue
        vl, vt, vr, vb = box(n)
        if vl >= cr-5 and vr <= r+16 and max(ct, vt) < min(cb, vb):
            values.append(float(re.match(r"[0-9.]+", text).group(0)))
    require(len(values) <= 1, "ambiguous-slider-value-" + caption)
    return ((l, t, r, b), values[0]) if len(values) == 1 else None


def read_geometry(caption, pattern):
    return locate(lambda tree: geometry(tree, caption, pattern), "slider-unavailable-" + caption)


def set_geometry(caption, target, pattern):
    bounds, current = read_geometry(caption, pattern)
    if current == target:
        return
    l, t, r, b = bounds
    low, high = l + 2, r - 2
    for _ in range(11):
        if low > high:
            break
        x = (low + high) // 2
        adb("shell", "input", "tap", str(x), str((t+b)//2))
        observed = observe(lambda tree: geometry(tree, caption, pattern), "slider-readback-" + caption)
        require(observed[0] == bounds, "slider-moved-" + caption)
        if observed[1] == target:
            return
        if observed[1] < target:
            low = x + 1
        else:
            high = x - 1
    raise Stop("slider-target-unproven-" + caption)


def selected_shape(root):
    n = action(root, SHAPE)
    if n is None:
        return None
    return True if n.get("selected") == "true" else None


def verify_recipe():
    locate(selected_shape, "shape-not-selected")
    locate(lambda root: color_value(root, "Fill", FILL), "fill-not-exact")
    locate(lambda root: color_value(root, "Outline", OUTLINE), "outline-not-exact")
    for caption, expected, pattern in GEOMETRY:
        _, actual = read_geometry(caption, pattern)
        require(actual == expected, "recipe-mismatch-" + caption)
    print("native-local-vector-readback=exact-shape-colors-five-slider-values", flush=True)


def open_library():
    root = body()
    options = [n for n in find(root, "Pointers") if n.get("clickable") == "true"]
    require(options, "pointers-navigation-unavailable")
    bottom = max(options, key=lambda n: box(n)[1])
    touch(bottom, long=True)
    observe(lambda tree: True if action(tree, "Edit new cursor") is not None else None,
            "library-unconfirmed")
    tap_caption("My designs")


def launch():
    adb("shell", "am", "start", "-W", "-n", PACKAGE + "/com.alroy.pointify.MainActivity")
    observe(lambda root: True if native(root) else None, "launcher-unconfirmed")


def exercise(apk, apksigner):
    global SERIAL
    require(os.environ.get("GITHUB_ACTIONS") == "true" and
            os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted" and
            os.environ.get("GITHUB_REPOSITORY") == "alroy214/Pointify", "hosted-qa-only")
    verify_apk(apk, apksigner)
    output, _ = command(("adb", "devices"))
    devices = [line.split() for line in output.splitlines()[1:] if line.strip()]
    require(len(devices) == 1 and len(devices[0]) == 2 and devices[0][1] == "device"
            and re.fullmatch(r"emulator-[0-9]+", devices[0][0]), "single-emulator-unconfirmed")
    SERIAL = devices[0][0]
    require(adb("shell", "getprop", "ro.kernel.qemu").strip() == "1", "not-an-emulator")
    pm, rc = command(("adb", "-s", SERIAL, "shell", "pm", "path", PACKAGE), check=False)
    require(rc == 1 and not pm.strip(), "existing-installation-refused")
    adb("shell", "wm", "size", "1080x1920")
    adb("shell", "wm", "density", "320")
    adb("shell", "settings", "put", "secure", "show_ime_with_hard_keyboard", "0")
    adb("shell", "cmd", "connectivity", "airplane-mode", "enable")
    adb("shell", "svc", "wifi", "disable")
    adb("shell", "svc", "data", "disable")
    offline()
    command(("adb", "-s", SERIAL, "install", str(apk)), timeout=90)
    state = adb("shell", "dumpsys", "package", PACKAGE)
    require(re.search(r"(?m)^\s*versionCode=102372(?:\s|$)", state) and
            re.search(r"(?m)^\s*versionName=0\.2\.58-preview-2372\s*$", state), "installed-version")
    installed = adb("shell", "pm", "path", PACKAGE).strip()
    require(re.fullmatch(r"package:/data/app/[^\r\n]+/base\.apk", installed), "installed-apk-path")
    digest = adb("shell", "sha256sum", installed.removeprefix("package:")).split()[0]
    require(digest == APK_SHA, "installed-apk-digest")
    print("stage1: signed2372 exact installed; offline; fresh emulator", flush=True)
    launch()
    open_library()
    require(not find(body(), TITLE), "fixture-already-present")
    tap_caption("Edit new cursor")
    tap_caption(SHAPE)
    set_color("Fill", FILL)
    set_color("Outline", OUTLINE)
    for row in GEOMETRY:
        set_geometry(*row)
    verify_recipe()
    tap_caption("Save")
    observe(lambda tree: True if find(tree, "Save your design") else None, "save-dialog-unconfirmed")
    enter_text(observe(field, "name-field-unavailable"), TITLE)
    require(find(body(), TITLE), "name-not-entered")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    touch(observe(lambda tree: action(tree, "Save"), "save-confirm-unavailable"))
    observe(lambda tree: True if not find(tree, "Save your design") else None, "save-not-confirmed")
    offline()
    adb("shell", "am", "force-stop", PACKAGE)
    launch()
    open_library()
    row = locate(lambda tree: action(tree, TITLE), "named-saved-card-absent")
    touch(row)
    observe(lambda tree: True if action(tree, "Save") is not None else None, "saved-editor-not-open")
    verify_recipe()
    offline()
    adb("shell", "am", "force-stop", PACKAGE)
    print("stage1: native local save and force-stop/reopen exact recipe verified; NO account or remote action", flush=True)


def self_test():
    root = ET.Element("hierarchy")
    def node(text, cls, bounds, **extra):
        return ET.SubElement(root, "node", {"package": PACKAGE, "class": cls,
                             "bounds": bounds, "text": text, "enabled": "true", **extra})
    first = node("Save", "android.widget.Button", "[20,100][500,160]", clickable="true")
    require(action(root, "Save") is first, "fixture-exact-action")
    second = node("Save", "android.widget.Button", "[20,200][500,260]", clickable="true")
    try:
        action(root, "Save")
        raise AssertionError("duplicate action accepted")
    except Stop:
        pass
    root.remove(second)
    node("Outline width", "android.widget.TextView", "[20,300][700,340]")
    value = node("3.0", "android.widget.TextView", "[900,300][1000,340]")
    bar = node("", "android.widget.SeekBar", "[20,350][1020,450]", **{"content-desc": "Outline width"})
    require(geometry(root, "Outline width", GEOMETRY[0][2]) == ((20,350,1020,450), 3.0), "fixture-slider")
    bar.set("enabled", "false")
    require(geometry(root, "Outline width", GEOMETRY[0][2]) is None, "fixture-disabled")
    bar.set("enabled", "true")
    value.set("text", "2.0")
    require(geometry(root, "Outline width", GEOMETRY[0][2])[1] != 3.0, "fixture-mismatch")
    print("stage1 synthetic locator contract passed; no emulator or remote access", flush=True)


if __name__ == "__main__":
    try:
        if sys.argv[1:] == ["--self-test"]:
            self_test()
        elif len(sys.argv) == 4 and sys.argv[1] == "--run-offline":
            exercise(Path(sys.argv[2]), sys.argv[3])
        else:
            raise Stop("explicit-offline-stage-required")
    except Stop as exc:
        print("stage1-stop=" + str(exc), file=sys.stderr)
        sys.exit(1)
    except Exception:
        print("stage1-stop=bounded-unclassified-error", file=sys.stderr)
        sys.exit(1)
