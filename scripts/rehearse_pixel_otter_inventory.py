"""Protected native publication for the three owner-approved Pixel Otter recipes.
No profile editing, hiding, deletion, import, provider bypass or credential logging.
"""
import os
import re
import shlex
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.alroy.pointify.preview"
REF = "refs/heads/review/408-pixel-otter-once-auth-read"
WORKFLOW = "alroy214/Pointify/.github/workflows/rehearse-pointify-pixel-otter-inventory.yml@" + REF
SCOPE = {
    "GITHUB_REPOSITORY": "alroy214/Pointify", "GITHUB_REPOSITORY_ID": "1485379041",
    "GITHUB_ACTOR_ID": "31711733", "GITHUB_EVENT_NAME": "push",
    "GITHUB_REF": REF, "GITHUB_WORKFLOW_REF": WORKFLOW, "GITHUB_RUN_ATTEMPT": "1",
    "RUNNER_ENVIRONMENT": "github-hosted",
}
SECRET_EMAIL = "POINTIFY_PIXEL_OTTER_EMAIL"
SECRET_PASSWORD = "POINTIFY_PIXEL_OTTER_PASSWORD"
EXPECTED_HANDLE = "POINTIFY_PIXEL_OTTER_EXPECTED_HANDLE"
EXPECTED_SHA = "POINTIFY_PIXEL_OTTER_REVIEWED_SHA"
BOUNDS = re.compile(r"\[(\d+),(\d+)]\[(\d+),(\d+)]")
HANDLE = re.compile(r"@pixel_otter_[0-9]{4}")
APPROVED_STATES = {"Published", "Hidden", "Draft"}
XML_PATH = "/data/local/tmp/pointify-test-allowlisted-ui.xml"


class Incomplete(Exception):
    """Only static recoverable flow status, never raw provider or subprocess output."""


def verify_workflow(env):
    if any(env.get(k) != v for k, v in SCOPE.items()):
        raise Incomplete("Protected owner-initiated workflow identity did not match.")
    reviewed = env.get(EXPECTED_SHA, "")
    if (not re.fullmatch(r"[0-9a-f]{40}", reviewed)
            or env.get("GITHUB_SHA") != reviewed or env.get("GITHUB_WORKFLOW_SHA") != reviewed):
        raise Incomplete("Protected exact reviewed workflow and app-control source did not match.")


def take_access(env):
    email, password, handle = (env.pop(k, "") for k in (SECRET_EMAIL, SECRET_PASSWORD, EXPECTED_HANDLE))
    if (not re.fullmatch(r"[A-Za-z0-9_.+@-]{4,128}", email) or email.count("@") != 1
            or not re.fullmatch(r"[\x21-\x7e]{8,128}", password) or "%" in password
            or not HANDLE.fullmatch(handle)):
        raise Incomplete("Fixed protected test-account inputs are absent or not representable without logging.")
    return email, password, handle


def adb(*args, data=None, timeout=25, phase="emulator command"):
    result = subprocess.run(("adb", *args), input=data, stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, timeout=timeout, check=False,
                            env={k: v for k, v in os.environ.items()
                                 if k not in (SECRET_EMAIL, SECRET_PASSWORD)})
    if result.returncode:
        raise Incomplete(f"Protected emulator step failed: {phase}.")
    return result.stdout


def body():
    # Retry only a read-only screen observation, never login or a tap.
    for attempt in range(3):
        try:
            adb("shell", "uiautomator", "dump", "--compressed", XML_PATH, phase="native screen observation")
            raw = adb("shell", "cat", XML_PATH, phase="private screen read")
            if len(raw) > 256_000:
                raise Incomplete("Protected screen observation exceeded its bounded size.")
            return ET.fromstring(raw)
        except ET.ParseError:
            if attempt == 2:
                raise Incomplete("Protected emulator returned incomplete native screen data.") from None
        except Incomplete:
            if attempt == 2:
                raise
        finally:
            # A cleanup failure stops the protected runner.
            adb("shell", "rm", "-f", XML_PATH, phase="private screen cleanup")
        time.sleep(.9)


def tags(node):
    # Exact native accessibility labels only; never output a raw tree.
    return {value.strip() for attribute in ("text", "content-desc")
            for value in re.split(r"\n|, ", node.get(attribute, "")) if value.strip()}


def center(node):
    match = BOUNDS.fullmatch(node.get("bounds", ""))
    if not match:
        raise Incomplete("Expected Android control did not have visible bounds.")
    a, b, c, d = map(int, match.groups())
    if a >= c or b >= d:
        raise Incomplete("Expected Android control did not have visible bounds.")
    return (a + c) // 2, (b + d) // 2


def locate(root, label):
    candidates = [n for n in root.iter("node") if n.get("package") == PACKAGE and label in tags(n)]
    if not candidates:
        raise Incomplete("Required protected native account control was not visible.")
    return candidates


def find(tree, label):
    return [n for n in tree.iter("node") if n.get("package") == PACKAGE and label in tags(n)]


def you(tree, *, hold=False):
    item = max(locate(tree, "You"), key=lambda n: center(n)[1])
    x, y = map(str, center(item))
    if hold:
        adb("shell", "input", "swipe", x, y, x, y, "760")
    else:
        adb("shell", "input", "tap", x, y)
    time.sleep(.8)


def secure_form(tree):
    # The empty Compose modal exports two nonclickable Sign in TextViews.
    # Only the below-fields text belongs to the clickable but disabled action.
    locate(tree, "Email")
    locate(tree, "Password")
    inputs = sorted((n for n in tree.iter("node") if n.get("package") == PACKAGE
                     and n.get("class") == "android.widget.EditText"
                     and n.get("enabled") == "true" and n.get("clickable") == "true"),
                    key=lambda n: center(n)[1])
    labels = [n for n in locate(tree, "Sign in")
              if n.get("class") == "android.widget.TextView" and n.get("clickable") == "false"]
    if (len(inputs) != 2 or [n.get("password") == "true" for n in inputs] != [False, True]
            or len(labels) != 2):
        raise Incomplete("Expected exact two-field native account form was not independently identified.")
    above = [n for n in labels if bounds(n)[3] < bounds(inputs[0])[1]]
    below = [n for n in labels if bounds(n)[1] > bounds(inputs[1])[3]]
    parents = {child: p for p in tree.iter() for child in p}
    action = parents.get(below[0]) if len(below) == 1 else None
    container = parents.get(action) if action is not None else None
    if (len(above) != 1 or action is None or action.get("package") != PACKAGE
            or action.get("class") != "android.view.View"
            or action.get("clickable") != "true" or action.get("enabled") != "false"
            or container is None or container.get("package") != PACKAGE
            or container.get("class") != "android.widget.ScrollView"
            or bounds(action)[1] <= bounds(inputs[1])[3]):
        raise Incomplete("Expected native account action did not match the verified empty form.")
    for node in (*inputs, action):
        x1, y1, x2, y2 = bounds(node)
        if not (0 <= x1 < x2 <= 1080 and 0 <= y1 < y2 <= 1920):
            raise Incomplete("Expected native account control bounds were not valid.")
    return tuple(map(center, (*inputs, action)))


def ime_is_shown():
    # Read only the system keyboard visibility flag; no populated hierarchy or output.
    return bool(re.search(rb"(?m)^\s*mInputShown=true\b",
                          adb("shell", "dumpsys", "input_method", phase="keyboard state")))


def restore_empty_form_geometry():
    if ime_is_shown():
        adb("shell", "input", "keyevent", "KEYCODE_BACK", phase="dismiss keyboard only")
        time.sleep(.6)
    if ime_is_shown():
        raise Incomplete("Native keyboard stayed visible; stopped before the next native action.")


def secure_submit(coordinates, email, password):
    # The only XML observation was taken when empty. Field focus shifts the
    # modal while IME is visible; restore the measured baseline between taps.
    (ex, ey), (px, py), (sx, sy) = coordinates

    def enter(x, y, value):
        commands = f"input tap {x} {y}\ninput text {shlex.quote(value)}\n".encode("ascii")
        adb("shell", "sh", "-s", data=commands, phase="one private native field entry")
        restore_empty_form_geometry()

    enter(ex, ey, email)
    enter(px, py, password)
    adb("shell", "input", "tap", str(sx), str(sy), phase="one native credential submission")
    time.sleep(10)
    adb("shell", "am", "force-stop", PACKAGE, phase="private process restart")


def launch():
    adb("shell", "monkey", "-p", PACKAGE, "-c", "android.intent.category.LAUNCHER", "1", phase="native app launch")
    time.sleep(2)


def exact_handle_visible(tree, expected):
    return {tag for node in tree.iter("node") if node.get("package") == PACKAGE
            for tag in tags(node) if re.fullmatch(r"@[a-z_]+_[0-9]{4}", tag)} == {expected}


def own_state(tree):
    # Only syntactically scoped visibility for the fixed Vector card. No detail,
    # overflow or modification tap; no inference of hidden slot/document IDs.
    parents = {child: p for p in tree.iter() for child in p}
    cards = set()
    for badge in find(tree, "My design"):
        node = badge
        for _ in range(4):
            node = parents.get(node)
            if node is None:
                break
            parts = list(node.iter("node"))
            if len(parts) > 26:
                break
            visible = set().union(*(tags(part) for part in parts))
            status = visible & APPROVED_STATES
            if {"Vector", "My design"} <= visible and len(status) == 1:
                cards.add((center(node), next(iter(status))))
                break
    if len(cards) != 1:
        raise Incomplete("The allowlisted own Vector card was absent or ambiguous; no account action was taken.")
    return next(iter(cards))[1]


def touch(x, y):
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(.35)


def nodes():
    return list(body().iter("node"))


def label(node):
    return tuple(node.get(key, "") for key in ("text", "content-desc", "resource-id"))


def bounds(node):
    m = BOUNDS.fullmatch(node.get("bounds", ""))
    return tuple(map(int, m.groups())) if m else (0, 0, 0, 0)


def center(node):
    x1, y1, x2, y2 = bounds(node)
    return (x1 + x2) // 2, (y1 + y2) // 2


def editor_find(values, *, node_type=None):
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


def editor_locate(values, *, node_type=None, directions=()):
    for move in (None, *directions):
        if move:
            swipe(move)
        options = editor_find(values, node_type=node_type)
        if options:
            return options[-1]
    raise RuntimeError("Expected local UI control unavailable: " + ", ".join(values or (node_type,)))


def editor_tap(values, **kw):
    touch(*center(editor_locate(values, **kw)))


def open_full_library():
    # A single Pointers tap only selects the matching Home section. The app
    # opens full Library on an intentional hold/double-click of its nav tab.
    options = editor_find(("Pointers",))
    if not options:
        raise RuntimeError("Pointers navigation tab unavailable.")
    target = max(options, key=lambda node: center(node)[1])
    x, y = center(target)
    adb("shell", "input", "swipe", str(x), str(y), str(x), str(y), "760")
    time.sleep(.8)


def color(label_text, hex_value):
    editor_tap((label_text,), directions=("down",) * 6)
    fields = editor_find((), node_type="EditText")
    if not fields:
        adb("shell", "input", "swipe", "535", "1260", "535", "680", "460")
        fields = editor_find((), node_type="EditText")
    if not fields:
        raise RuntimeError("Exact HEX editor was not visible.")
    # The native editor lays out HEX above its RGB row. Do not edit an R/G/B channel.
    field = min(fields, key=lambda node: center(node)[1])
    touch(*center(field))
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_END")
    adb("shell", "input", "keyevent", *(["KEYCODE_DEL"] * 10))
    adb("shell", "input", "text", hex_value)
    if not editor_find((hex_value,), node_type="EditText"):
        raise RuntimeError("Expected exact native HEX input was not observed.")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    editor_tap(("Apply color",))
    time.sleep(.25)




# Only the three approved native vector recipes; default names never become
# public titles. No profile import, direct writes or hidden resource endpoints.
RECIPES = (
    ("Mint Frame", "Classic arrow", "222B30", "86C8AB", 34, 2.4, 18, 10),
    ("Amber Cut", "Diamond", "DFA84C", "593616", 36, 2.6, 50, 50),
    ("Ivory Tide", "Studio arrow", "FFF3D8", "223968", 34, 2.2, 16, 12),
)
CONSENT = "I want to share this design and its category with anyone browsing the community."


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
    raise Incomplete("Required recipe slider and displayed value were not uniquely verified.")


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
            raise Incomplete("Recipe slider moved while setting its value.")
        if got < goal:
            lo = at + 1
        else:
            hi = at - 1
    raise Incomplete("The exact approved vector setting was not visible; no publish was requested.")


def same_screen(check, attempts=8):
    for _ in range(attempts):
        tree = body()
        if check(tree):
            return tree
        time.sleep(.55)
    raise Incomplete("Expected native publication control or status did not appear.")


def inside(inner, outer):
    a, b, c, d = bounds(inner)
    x, y, z, w = bounds(outer)
    return 0 <= x <= a < c <= z <= 1080 and 0 <= y <= b < d <= w <= 1920


def nearest_action(tree, text, phase):
    # Source-derived Compose action shapes: direct semantics or a Text child
    # of its action, including the nested menu Text/Column. Never climb into
    # a scroll container or select a coordinate detached from its exact label.
    parents = {child: p for p in tree.iter() for child in p}
    actions = set()
    for caption in find(tree, text):
        node = caption
        for _ in range(3):
            if (node is None or node.get("package") != PACKAGE
                    or node.get("class") not in {"android.view.View", "android.widget.Button",
                                                 "android.widget.TextView"}
                    or not inside(caption, node)):
                break
            if node.get("clickable") == "true":
                actions.add(node)
                break
            node = parents.get(node)
    if len(actions) != 1:
        raise Incomplete(f"Exact {phase} control was absent or ambiguous.")
    action = next(iter(actions))
    if action.get("enabled") != "true":
        raise Incomplete(f"Exact {phase} control is disabled in the native app.")
    return action


def tap_action(node, phase):
    adb("shell", "input", "tap", *map(str, center(node)), phase=phase)


def only_consent_checkbox(tree, checked):
    checkboxes = [n for n in tree.iter("node") if n.get("package") == PACKAGE
                  and n.get("class") == "android.widget.CheckBox"
                  and n.get("enabled") == "true" and n.get("clickable") == "true"
                  and n.get("checked") == checked and inside(n, n)]
    labels = find(tree, CONSENT)
    if len(checkboxes) != 1 or len(labels) != 1:
        raise Incomplete("Exact native consent text and checkbox state were not uniquely verified.")
    # They belong to the same source Row; the two visual bounds must overlap vertically.
    _, top, _, bottom = bounds(checkboxes[0])
    _, label_top, _, label_bottom = bounds(labels[0])
    if max(top, label_top) >= min(bottom, label_bottom):
        raise Incomplete("Native checkbox did not align with the exact publication consent.")
    return checkboxes[0]


def create_and_publish(recipe):
    name, shape, fill, outline, size, stroke, hot_x, hot_y = recipe
    if recipe not in RECIPES:
        raise Incomplete("Unapproved recipe.")
    adb("shell", "am", "force-stop", PACKAGE, phase="reset navigation, not app data")
    launch()
    open_full_library()
    if editor_find((name,)):
        raise Incomplete("A matching saved recipe already exists; refusing duplicate publication.")
    editor_tap(("Edit new cursor",), directions=("down",) * 4)
    editor_tap((shape,), directions=("down",) * 6)
    color("Fill", fill)
    color("Outline", outline)
    set_recipe_slider("Outline width", stroke, r"[0-4]\.[0-9]", .01)
    set_recipe_slider("Size", size, r"[0-9]{1,2}", .01)
    set_recipe_slider("Horizontal", hot_x, r"[0-9]{1,2}%", .01)
    set_recipe_slider("Vertical", hot_y, r"[0-9]{1,2}%", .01)

    for move in ("up",) * 7:
        if editor_find(("Save", "More design actions")):
            break
        swipe(move)
    if editor_find(("Save",)):
        editor_tap(("Save",))
    else:
        editor_tap(("More design actions",))
        editor_tap(("Save as New Design",))
    editor_locate(("Save your design",))
    print(f"Exact displayed recipe settings verified before save: {name}.", flush=True)
    editor_tap((), node_type="EditText")
    adb("shell", "input", "text", name.replace(" ", "%s"))
    editor_locate((name,), node_type="EditText")
    print("Exact approved name entered; verifying the keyboard before Save.", flush=True)
    restore_empty_form_geometry()
    editor_locate(("Save your design",))
    editor_locate((name,), node_type="EditText")
    print("Keyboard closed and exact approved name rechecked; submitting one local Save.", flush=True)
    editor_tap(("Save",))
    for _ in range(5):
        tree = nodes()
        if tree and not any(n.get("package") == PACKAGE and "Save your design" in label(n) for n in tree):
            break
    else:
        raise Incomplete("Native Save dialog did not close after submitting the exact name.")
    print(f"Native Save dialog completed: {name}.", flush=True)

    editor_tap(("Share",))
    print("Native Share menu requested.", flush=True)
    tree = same_screen(lambda t: bool(find(t, "Share to Community")))
    action = nearest_action(tree, "Share to Community", "Share to Community menu action")
    print("Exact native Share to Community action verified; opening review.", flush=True)
    tap_action(action, "open publication review")
    review = same_screen(lambda t: bool(find(t, CONSENT)))
    if not find(review, "Publish design") or not find(review, name):
        raise Incomplete("The native public review did not show the exact saved recipe; stopped before approval.")
    print("Exact saved design and consent text verified in native publication review.", flush=True)
    if find(review, "Creative"):
        action = nearest_action(review, "Creative", "Creative category")
        tap_action(action, "choose Creative category once")
        print("Native Creative category action submitted once.", flush=True)
        review = body()
    checkbox = only_consent_checkbox(review, "false")
    if not find(review, name):
        raise Incomplete("Native consent review no longer shows the exact approved design.")
    tap_action(checkbox, "approve exact public review once")
    review = body()
    only_consent_checkbox(review, "true")
    if not find(review, name):
        raise Incomplete("The checked consent review no longer matches the approved recipe.")
    action = nearest_action(review, "Publish design", "Publish design button")
    print("Exact checked consent and enabled final Publish action verified.", flush=True)
    tap_action(action, "one final native publication submission")
    print(f"One publication request submitted for the exact recipe: {name}; not yet verified.", flush=True)
    same_screen(lambda t: bool(find(t, "Published")) and not find(t, CONSENT), attempts=12)
    print(f"Native published status observed: {name}.", flush=True)

def run(apk, env):
    verify_workflow(env)
    try:
        adb("shell", "wm", "size", "1080x1920")
        adb("shell", "wm", "density", "320")
        # Prevent system autofill or IME layout shifts on this disposable device.
        adb("shell", "settings", "put", "secure", "autofill_service", "null")
        adb("shell", "settings", "put", "secure", "show_ime_with_hard_keyboard", "0")
        adb("install", apk, timeout=60, phase="signed APK installation")
        if not re.search(rb"(?m)^\s*versionName=.*1020(?:\s|$)", adb("shell", "dumpsys", "package", PACKAGE)):
            raise Incomplete("Installed package did not attest the exact Preview version.")
        launch()
        you(body())
        if ime_is_shown():
            raise Incomplete("Expected the empty form with keyboard closed before credentials.")
        coordinates = secure_form(body())
        email, password, expected = take_access(env)
        secure_submit(coordinates, email, password)
        del email, password, coordinates
        launch()
        you(body(), hold=True)
        verified = False
        for _ in range(5):
            account = body()
            if exact_handle_visible(account, expected) and not find(account, "Send verification email"):
                verified = True
                break
            time.sleep(.8)
        if not verified:
            raise Incomplete("Independent approved Pixel Otter profile identity was not established.")
        print("Verified the protected test-account profile identity through the native app.", flush=True)
        for recipe in RECIPES:
            create_and_publish(recipe)
    finally:
        # The hosted device and session are not reused or exported.
        adb("shell", "am", "force-stop", PACKAGE)
        adb("shell", "pm", "clear", PACKAGE)


if __name__ == "__main__":
    try:
        run(sys.argv[1], os.environ)
    except Incomplete as error:
        raise SystemExit(str(error)) from None
    except Exception:
        raise SystemExit("Protected native publishing pass stopped. No subsequent recipe was submitted.") from None
