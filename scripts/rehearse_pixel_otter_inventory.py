"""One protected sequence: exact native UI and bounded independent verification."""
import os
import struct
import urllib.error
import urllib.parse
import urllib.request
import re
import json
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


class Incomplete(Exception):
    """Only static recoverable flow status, never raw provider or subprocess output."""


PHASE = "workflow_identity"
RECIPE = "none"
STAGES = frozenset({
    "workflow_identity", "account_inputs", "emulator_settings", "target_install",
    "instrument_install", "package_fence", "private_pipe_setup", "instrument_start",
    "owner_preflight_command", "owner_preflight_result", "preexisting_github",
    "native_ui_submit", "native_launcher_resolve", "native_launcher_start", "native_account_check", "owner_after_submit_command", "owner_after_submit_result",
    "native_account_confirmed",
    "native_library_open",
    "native_duplicate_check",
    "native_editor_open",
    "native_editor_shape",
    "native_editor_fill",
    "native_editor_outline",
    "native_editor_geometry",
    "native_save_prepare",
    "native_save_confirm",
    "native_local_proof",
    "native_share_open",
    "native_publish_tap",
    "github_after_submit", "session_finished", "private_input_cleanup",
})
REASONS = frozenset({
    "unavailable", "adb_exit", "adb_deadline", "owner_state_unproven",
    "editor_slider_caption_unavailable", "editor_slider_action_node_unavailable",
    "editor_slider_range_unavailable", "editor_slider_action_rejected", "editor_slider_raw_value_mismatch",
    "editor_slider_touch_unproven",
    "instrument_start_unproven", "instrument_bootstrap_unavailable", "instrument_auth_unavailable",
    "command_transport_unavailable", "launcher_identity_unproven", "launcher_start_unavailable",
    "account_tree_unavailable", "account_route_unavailable", "account_login_visible", "account_identity_unconfirmed",
    "live_owner_github_disagree", "new_native_not_verified", "github_not_live",
    "owner_exact_nonpublic_needs_bound_ui", "owner_ambiguous_similar_recipe",
})


OWNER_PROOF_CODES = frozenset({
    "BOOTSTRAP", "PENDING_WRITES", "SESSION", "PROFILE_INITIAL", "INVENTORY",
    "CLASSIFICATION", "NEAR_VECTOR", "ANONYMOUS_WITNESS", "ROW_REREAD",
    "PROFILE_FINAL", "TRANSPORT", "MATCHED_NONPUBLIC",
})


class StageStop(Incomplete):
    def __init__(self, reason):
        self.reason = reason if reason in REASONS else "unavailable"


def mark(phase, recipe=None):
    global PHASE, RECIPE
    if phase not in STAGES or (recipe is not None and recipe not in {"MINT", "AMBER", "IVORY"}):
        raise StageStop("unavailable")
    PHASE = phase
    if recipe is not None:
        RECIPE = recipe
    print("pointify-phase=" + PHASE + ";recipe=" + RECIPE, flush=True)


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
            or handle != "@pixel_otter_0260"):
        raise Incomplete("Fixed protected test-account inputs are absent or not representable without logging.")
    return email, password, handle


def adb(*args, data=None, timeout=25, phase="emulator command"):
    try:
        result = subprocess.run(("adb", *args), input=data, stdout=subprocess.PIPE,
                                stderr=subprocess.DEVNULL, timeout=timeout, check=False,
                                env={k: v for k, v in os.environ.items()
                                     if k not in (SECRET_EMAIL, SECRET_PASSWORD)})
    except subprocess.TimeoutExpired:
        raise StageStop("adb_deadline") from None
    if result.returncode:
        raise StageStop("adb_exit")
    return result.stdout


BOUNDS = re.compile(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]")
XML_PATH = "/data/local/tmp/pointify-test-allowlisted-ui.xml"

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


def exact_handle_visible(tree, expected):
    return {tag for node in tree.iter("node") if node.get("package") == PACKAGE
            for tag in tags(node) if re.fullmatch(r"@[a-z_]+_[0-9]{4}", tag)} == {expected}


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


def locate_visible_slider_region(label_value):
    for move in (None, "down", "down", "down", "down", "down"):
        if move:
            swipe(move)
        # Scroll discovery only. The instrumentation requires a unique actual SetProgress
        # node and raw value; rounded display text is not evidence or a prerequisite.
        found = find(body(), label_value)
        if found:
            return
    raise StageStop("editor_slider_caption_unavailable")


def set_visible_snapped_control(label_value, target, value_pattern):
    # Trusted #618 snaps these four actual editor controls on the ordinary touch path.
    # Never tap an inferred rectangle: require one exact visible SeekBar with that label.
    def observation():
        root = body()
        controls = [n for n in find(root, label_value)
                    if n.get("class") == "android.widget.SeekBar" and n.get("enabled") == "true"]
        captions = [n for n in find(root, label_value) if n.get("text") == label_value and n not in controls]
        if len(controls) != 1 or len(captions) != 1:
            raise StageStop("editor_slider_touch_unproven")
        control, caption = controls[0], captions[0]
        left, top, right, bottom = bounds(control)
        if not 0 <= left < right <= 1080 or not 0 <= top < bottom <= 1920:
            raise StageStop("editor_slider_touch_unproven")
        heading = center(caption)[1]
        values = [n.get("text", "") for n in root.iter() if n.get("package") == PACKAGE and
                  re.fullmatch(value_pattern, n.get("text", "")) and abs(center(n)[1] - heading) <= 20 and
                  bounds(n)[0] >= bounds(caption)[2] - 5]
        if len(values) != 1:
            raise StageStop("editor_slider_touch_unproven")
        return (left, top, right, bottom), float(values[0].removesuffix("%"))

    original, value = observation()
    if value == target:
        return  # Exact saved profile fence still applies, even without changing this control.
    left, top, right, bottom = original
    lo, hi = left + 2, right - 2
    for _ in range(11):
        if lo > hi:
            break
        x = (lo + hi) // 2
        touch(x, (top + bottom) // 2)
        current, value = observation()
        if current != original:
            raise StageStop("editor_slider_touch_unproven")
        if value == target:
            return
        if value < target:
            lo = x + 1
        else:
            hi = x - 1
    raise StageStop("editor_slider_touch_unproven")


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


def prove_native_account():
    entered = False
    app_seen = False
    you_caption_seen = False
    profile_caption_seen = False
    you_action_seen = False
    for _ in range(5):
        try:
            adb("shell", "uiautomator", "dump", "--compressed", XML_PATH, timeout=9)
            raw = adb("shell", "cat", XML_PATH, timeout=3)
            tree = ET.fromstring(raw) if len(raw) <= 256_000 else None
        except (ET.ParseError, StageStop):
            tree = None
        finally:
            adb("shell", "rm", "-f", XML_PATH, timeout=3)
        if tree is None or not any(n.get("package") == PACKAGE for n in tree.iter()):
            continue
        app_seen = True
        if exact_handle_visible(tree, "@pixel_otter_0260"):
            return entered
        if find(tree, "Sign in") and any(n.get("package") == PACKAGE and
                n.get("class") == "android.widget.EditText" for n in tree.iter()):
            raise StageStop("account_login_visible")
        if not entered:
            profile = find(tree, "My profile")
            you_captions = find(tree, "You")
            you_caption_seen |= bool(you_captions)
            profile_caption_seen |= bool(profile)
            parents = {child: parent for parent in tree.iter() for child in parent}
            targets = set()
            for caption in you_captions:
                node = caption
                # Compose puts combinedClickable on the tab Column, not its Text child.
                for _ in range(4):
                    if (node is None or node.get("package") != PACKAGE or
                            not inside(caption, node)):
                        break
                    if (node.get("long-clickable") == "true" and node.get("enabled") == "true"
                            and node.get("class") in {"android.view.View", "android.widget.Button",
                                                      "android.widget.TextView"} and center(node) != (0, 0)):
                        targets.add(node)
                        break
                    node = parents.get(node)
            you_action_seen |= bool(targets)
            if profile:
                try:
                    tile = nearest_action(tree, "My profile", "native profile")
                except Incomplete:
                    tile = None
                if tile is not None:
                    tap_action(tile, "open native My profile")
                    entered = True
            if not entered and len(targets) == 1:
                x, y = map(str, center(next(iter(targets))))
                adb("shell", "input", "swipe", x, y, x, y, "760", phase="expand unique native You")
                entered = True
        time.sleep(.7)
    print("pointify-account-affordance=you-caption:" + str(int(you_caption_seen))
          + ";you-action:" + str(int(you_action_seen)) + ";profile-caption:" + str(int(profile_caption_seen)),
          flush=True)
    raise StageStop("account_identity_unconfirmed" if entered else
                    "account_route_unavailable" if app_seen else "account_tree_unavailable")


def create_and_publish(recipe, editor_proof):
    name, shape, fill, outline, size, stroke, hot_x, hot_y = recipe
    if recipe not in RECIPES:
        raise Incomplete("Unapproved recipe.")
    component = PACKAGE + "/com.alroy.pointify.MainActivity"
    mark("native_launcher_resolve")
    resolved = adb("shell", "cmd", "package", "resolve-activity", "--brief", "--user", "current",
                   "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", PACKAGE,
                   phase="resolve installed Preview launcher")
    lines = resolved.splitlines()
    if len(resolved) > 8192 or not lines or lines[-1].strip() != component.encode("ascii"):
        raise StageStop("launcher_identity_unproven")
    mark("native_launcher_start")
    # First recipe starts a fresh task. Later recipes restore its normal Home screen
    # without stopping the installed package or the authenticated instrumentation.
    flags = "0x10000000" if name == "Mint Frame" else "0x10008000"
    result = adb("shell", "am", "start", "-W", "--user", "current", "-f", flags,
                 "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-n", component,
                 phase="open ordinary native Preview launcher")
    if len(result) > 8192 or re.search(rb"(?mi)^\s*(?:Error|Exception)", result) or not re.search(
        rb"(?mi)^\s*Status:\s*ok\s*$", result
    ):
        raise StageStop("launcher_start_unavailable")
    mark("native_account_check")
    opened_account = prove_native_account()
    mark("native_account_confirmed")
    if opened_account:
        adb("shell", "input", "keyevent", "KEYCODE_BACK", phase="leave account panel without changes")
    mark("native_library_open")
    open_full_library()
    mark("native_duplicate_check")
    if editor_find((name,)):
        raise Incomplete("A matching saved recipe already exists; refusing duplicate publication.")
    mark("native_editor_open")
    editor_tap(("Edit new cursor",), directions=("down",) * 4)
    mark("native_editor_shape")
    editor_tap((shape,), directions=("down",) * 6)
    mark("native_editor_fill")
    color("Fill", fill)
    mark("native_editor_outline")
    color("Outline", outline)
    mark("native_editor_geometry")
    for field, label_value, target, value_pattern in (
        ("STROKE", "Outline width", stroke, r"[0-4]\.[0-9]"),
        ("SIZE", "Size", size, r"[0-9]{1,2}"),
        ("X", "Horizontal", hot_x, r"[0-9]{1,2}%"),
        ("Y", "Vertical", hot_y, r"[0-9]{1,2}%"),
    ):
        print("pointify-editor-slider=" + field + ";phase=discovery", flush=True)
        locate_visible_slider_region(label_value)
        print("pointify-editor-slider=" + field + ";phase=exact_action", flush=True)
        try:
            editor_proof(field)
        except StageStop as error:
            if error.reason != "editor_slider_action_node_unavailable":
                raise
            set_visible_snapped_control(label_value, target, value_pattern)
            print("pointify-editor-slider=" + field + ";phase=snapped_display_pending_local_proof", flush=True)
        else:
            print("pointify-editor-slider=" + field + ";phase=raw_value_verified", flush=True)

    mark("native_save_prepare")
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
    mark("native_save_confirm")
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
    mark("native_local_proof")
    editor_proof("LOCAL")
    print(f"Exact saved vector independently confirmed before native Share: {name}.", flush=True)

    mark("native_share_open")
    editor_tap(("Share",))
    print("Native Share menu requested.", flush=True)
    tree = same_screen(lambda t: bool(find(t, "Share to Community")))
    action = nearest_action(tree, "Share to Community", "Share to Community menu action")
    # Preview 6130's approved exact menu action calls
    # publishExplicitOwnedShape in the background. Do not expect or simulate
    # a second consent dialog, tap Retry, or resubmit after an uncertain result.
    print(f"Submitting the single native Community action: {name}.", flush=True)
    mark("native_publish_tap")
    tap_action(action, "one approved native publication submission")


def classify_reply(payload, recipe):
    if len(payload) > 128:
        raise Incomplete("Native owner evidence exceeded its bound.")
    outcome = payload.decode("ascii").strip()
    if outcome == "not_observed":
        return outcome
    if outcome.startswith("conflict|"):
        summary = re.fullmatch(
            r"exact=((?:10|[0-9])(?:,(?:10|[0-9])){3});near=((?:10|[0-9])(?:,(?:10|[0-9])){3});mask=(0|[1-9]|[12][0-9]|3[01])",
            outcome[9:],
        )
        if summary is None:
            raise StageStop("owner_state_unproven")
        exact, near = (tuple(map(int, part.split(","))) for part in summary.groups()[:2])
        mask = int(summary.group(3))
        if sum(exact) + sum(near) > 10 or bool(sum(near)) != bool(mask):
            raise StageStop("owner_state_unproven")
        print("pointify-owner-conflict=" + summary.group(), flush=True)
        if sum(exact) == 1 and exact[1] == 0:
            raise StageStop("owner_exact_nonpublic_needs_bound_ui")
        raise StageStop("owner_ambiguous_similar_recipe")
    if outcome.startswith("unproven|"):
        code = outcome[9:]
        if code in OWNER_PROOF_CODES:
            print("pointify-owner-proof=" + code, flush=True)
        raise StageStop("owner_state_unproven")
    if re.match(r"found\|(?:[1-9]|10)\|(?:draft|hidden|account_hidden)\|", outcome):
        print("pointify-owner-proof=MATCHED_NONPUBLIC", flush=True)
        raise StageStop("owner_state_unproven")
    pattern = r"found\|(?:[1-9]|10)\|published\|[0-9]{1,12}\|[0-9]{1,9}\|[0-9]{1,12}\|[0-9]{1,9}"
    if not re.fullmatch(pattern, outcome):
        raise StageStop("owner_state_unproven")
    return outcome



def github_bytes(url, maximum, *, asset=False, missing_ok=False):
    allowed_assets = {"release-assets.githubusercontent.com", "objects.githubusercontent.com"}

    class AssetRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, request, fp, status, message, headers, target):
            dest = urllib.parse.urlsplit(target)
            if (asset and status in {301, 302, 303, 307, 308} and dest.scheme == "https"
                    and dest.hostname in allowed_assets and not dest.username and not dest.password and dest.port is None):
                return super().redirect_request(request, fp, status, message, headers, target)
            return None

    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), AssetRedirect())
    request = urllib.request.Request(url, headers={"Accept": "*/*", "Cache-Control": "no-cache",
                                                   "User-Agent": "Pointify-protected-native-read"})
    try:
        with opener.open(request, timeout=12) as reply:
            final = urllib.parse.urlsplit(reply.geturl())
            if (reply.status != 200 or (reply.geturl() != url and (not asset or final.hostname not in allowed_assets))
                    or reply.headers.get("Content-Encoding")):
                raise Incomplete("GitHub public gallery returned unexpected response framing.")
            body = reply.read(maximum + 1)
            if not 0 < len(body) <= maximum:
                raise Incomplete("GitHub public gallery response exceeded the fixed verification bound.")
            return body
    except urllib.error.HTTPError as error:
        if missing_ok and error.code == 404:
            return None
        raise Incomplete("GitHub public gallery read failed; no next publication attempted.") from None


def inspect_github(recipe):
    # Public creator index at an exact main commit, then its true linked cursor page and download pair.
    # Name is a UX label; match the approved vector itself and creator, never public title alone.
    name, _, fill, outline, size, stroke, x, y = recipe
    shape = {"Mint Frame": "ClassicArrow", "Amber Cut": "Diamond", "Ivory Tide": "Arrow"}[name]
    def f32(value):
        return struct.unpack("!f", struct.pack("!f", value))[0]
    colors = [int("ff" + value, 16) - (1 << 32) for value in (fill, outline)]
    def matches(profile):
        if not isinstance(profile, dict):
            return False
        if not (profile.get("format") == "pointify-profile" and profile.get("version") == 1 and
                profile.get("shape") == shape and
                [profile.get("fill"), profile.get("outline")] == colors and
                "image" in profile and profile["image"] is None):
            return False
        values = [profile.get(k) for k in ("size", "stroke", "opacity", "x", "y")]
        return all(type(v) in (int, float) and abs(v) <= 100 for v in values) and (
            list(map(f32, values)) == list(map(f32, (size, stroke, 1, x / 100, y / 100))))
    ref = json.loads(github_bytes("https://api.github.com/repos/alroy214/Pointify/git/ref/heads/main", 8192))
    commit = ref["object"]["sha"]
    if ref.get("ref") != "refs/heads/main" or not re.fullmatch("[0-9a-f]{40}", commit):
        raise Incomplete("GitHub main gallery revision did not verify.")
    docs = "https://raw.githubusercontent.com/alroy214/Pointify/" + commit + "/docs/community-cursor-library/"
    creator = github_bytes(docs + "creators/pixel_otter_0260/README.md", 65536).decode()
    if not creator.startswith("# pixel_otter_0260\n"):
        raise Incomplete("GitHub creator identity did not verify.")
    regular = re.search(r"(?ms)^## Regular\s*\n(.*?)(?=^## |\Z)", creator)
    stems = sorted(set(re.findall(r"\.\./\.\./cursors/(cursor-[0-9a-f]{64})\.md", regular[1] if regular else "")))
    if len(stems) > 25:
        raise Incomplete("GitHub creator gallery exceeded the exact reviewed inventory bound.")
    releases = "https://github.com/alroy214/Pointify/releases/download/community-cursor-library/"
    matched = []
    for stem in stems:
        profile = json.loads(github_bytes(releases + stem + ".pointify", 200000, asset=True))
        if not matches(profile):
            continue
        page = github_bytes(docs + "cursors/" + stem + ".md", 12000).decode()
        if not ("Type: Regular\n" in page and "[\x60pixel_otter_0260\x60](../creators/pixel_otter_0260/)" in page and
                releases + stem + ".pointify" in page and releases + stem + ".png" in page):
            raise Incomplete("GitHub matched artwork lacked its exact Regular creator page and links.")
        image = github_bytes(releases + stem + ".png", 512000, asset=True)
        if not image.startswith(b"\x89PNG\r\n\x1a\n"):
            raise Incomplete("GitHub matched artwork did not have a public PNG asset.")
        matched.append(stem)
    if len(matched) > 1:
        raise Incomplete("GitHub matched more than one public cursor for this exact creator vector.")
    return (commit, matched[0]) if matched else None


def run(app, instrument, env):
    mark("workflow_identity")
    verify_workflow(env)
    mark("account_inputs")
    email, password, _ = take_access(env)
    mark("emulator_settings")
    adb("shell", "wm", "size", "1080x1920")
    adb("shell", "wm", "density", "320")
    adb("shell", "settings", "put", "secure", "show_ime_with_hard_keyboard", "0")
    mark("target_install")
    adb("install", app, timeout=60, phase="reviewed debug target installation")
    mark("instrument_install")
    adb("install", instrument, timeout=60, phase="reviewed instrumentation installation")
    mark("package_fence")
    if not re.search(rb"(?m)^\s*versionName=.*6130(?:\s|$)", adb("shell", "dumpsys", "package", PACKAGE)):
        raise Incomplete("Installed diagnostic target is not the expected Preview 6130 source variant.")
    native = "run-as " + PACKAGE
    private_input = "files/pointify-mint-read-once.json"
    queue = "files/pointify-live-owner-command"
    replies = "files/pointify-live-owner-proof"
    ready = "files/pointify-live-owner-ready"
    opts = {k: v for k, v in os.environ.items() if k not in (SECRET_EMAIL, SECRET_PASSWORD)}
    instrumentation = None
    try:
        mark("private_pipe_setup")
        create = (native + " sh -c 'umask 077; set -euC; mkdir -p files; mkfifo " + queue + " " + replies +
                  "; test -p " + queue + "; test -p " + replies + "; cat > " + private_input + "'")
        adb("shell", "-T", create, data=json.dumps({"email": email, "password": password}).encode("ascii"),
            phase="one private same-app sign-in input transfer")
        del email, password
        mark("instrument_start")
        instrumentation = subprocess.Popen((
            "adb", "shell", "am", "instrument", "-w", "-r", "-e", "class",
            "'com.alroy.pointify.PreviewMintFrameOwnerDiagnosticTest#verifySequentialOwnerPublicationsInOneProcess'",
            "com.alroy.pointify.preview.test/androidx.test.runner.AndroidJUnitRunner",
        ), stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, env=opts)

        # Do not open the command FIFO until the test explicitly reached its read loop.
        startup = b""
        deadline = time.monotonic() + 42
        while time.monotonic() < deadline:
            observed = adb("shell", "-T", native + " sh -c 'test ! -f " + ready + " || head -c 24 " + ready + "'",
                           timeout=5, phase="bounded native readiness observation").strip()
            if observed in (b"STARTED", b"AUTH", b"AUTH_UNAVAILABLE", b"READY"):
                startup = observed
            if startup == b"READY":
                break
            if instrumentation.poll() is not None or startup == b"AUTH_UNAVAILABLE":
                break
            time.sleep(.5)
        if startup != b"READY" or instrumentation.poll() is not None:
            raise StageStop("instrument_auth_unavailable" if startup in (b"AUTH", b"AUTH_UNAVAILABLE")
                            else "instrument_bootstrap_unavailable" if startup == b"STARTED"
                            else "instrument_start_unproven")

        def request(command, *, after=False):
            editor = re.fullmatch(r"(?:MINT|AMBER|IVORY)_(?:STROKE|SIZE|X|Y|LOCAL)", command) is not None
            if not editor and command not in {"MINT", "AMBER", "IVORY", "FINISH"}:
                raise StageStop("unavailable")
            if command != "FINISH" and not editor:
                mark("owner_after_submit_command" if after else "owner_preflight_command", command)
            if instrumentation.poll() is not None:
                raise StageStop("command_transport_unavailable")
            try:
                adb("shell", "-T", native + " sh -ec 'test -p " + queue + "; cat > " + queue + "'",
                    data=(command + "\n").encode("ascii"), timeout=10, phase="one protected owner read request")
            except StageStop:
                raise StageStop("command_transport_unavailable") from None
            if command != "FINISH":
                if not editor:
                    mark("owner_after_submit_result" if after else "owner_preflight_result", command)
                return adb("shell", "-T", native + " sh -ec 'test -p " + replies + "; cat " + replies + "'",
                           timeout=65, phase="one bounded live owner/public result")

        for code, recipe in zip(("MINT", "AMBER", "IVORY"), RECIPES):
            name = recipe[0]
            prior = classify_reply(request(code), name)
            mark("preexisting_github", code)
            gallery_before = inspect_github(recipe)
            if prior == "not_observed":
                if gallery_before is not None:
                    raise StageStop("live_owner_github_disagree")
                mark("native_ui_submit", code)
                def exact_editor_proof(field):
                    outcome = request(code + "_" + field).strip()
                    errors = {
                        b"editor-error|action_node": "editor_slider_action_node_unavailable",
                        b"editor-error|range_unavailable": "editor_slider_range_unavailable",
                        b"editor-error|action_rejected": "editor_slider_action_rejected",
                        b"editor-error|raw_value_mismatch": "editor_slider_raw_value_mismatch",
                    }
                    if outcome in errors:
                        raise StageStop(errors[outcome])
                    if outcome != b"exact-editor-ok":
                        raise Incomplete("Exact unrounded editor or saved-profile proof unavailable.")
                create_and_publish(recipe, exact_editor_proof)
                # This is one independent server observation, not a retry loop or rendered image substitute.
                result = classify_reply(request(code, after=True), name)
                if result == "not_observed":
                    raise StageStop("new_native_not_verified")
                mark("github_after_submit", code)
                # Read-only observation while an already-committed durable server event propagates.
                # Never re-open the app or repeat the publication action.
                gallery_after = None
                deadline = time.monotonic() + 75
                for _ in range(6):
                    if time.monotonic() >= deadline:
                        break
                    gallery_after = inspect_github(recipe)
                    if gallery_after is not None:
                        break
                    time.sleep(min(8, max(0, deadline - time.monotonic())))
                if gallery_after is None:
                    raise StageStop("github_not_live")
                print(f"{name}: exact native owner/public and GitHub artwork verified at {gallery_after[0]}", flush=True)
            else:
                if gallery_before is None:
                    raise StageStop("github_not_live")
                print(f"{name}: pre-existing exact native/GitHub artwork verified; skipped duplicate.", flush=True)
        mark("session_finished")
        request("FINISH")
        result, _ = instrumentation.communicate(timeout=30)
        if len(result) > 32768 or not re.search(rb"(?m)^INSTRUMENTATION_CODE: -1\r?$", result):
            raise Incomplete("The single instrumentation session did not finish cleanly.")
    finally:
        first_error = sys.exc_info()[0] is not None
        try:
            if instrumentation is not None and instrumentation.poll() is None:
                instrumentation.kill()
                instrumentation.communicate(timeout=10)
            adb("shell", "-T", native + " rm -f " + private_input + " " + queue + " " + replies + " " + ready,
                phase="remove own ephemeral diagnostic input")
        except Exception:
            # Cleanup must never overwrite the original phase/classification.
            if not first_error:
                mark("private_input_cleanup")
                raise StageStop("unavailable") from None


def redacted_failure(error):
    typed_ui_failure = {"native_account_check":"account_observation_error","native_account_confirmed":"account_close_error","native_library_open":"library_open_error","native_duplicate_check":"local_duplicate_check_error","native_editor_open":"editor_open_error","native_editor_shape":"editor_shape_error","native_editor_fill":"editor_fill_error","native_editor_outline":"editor_outline_error","native_editor_geometry":"editor_geometry_error","native_save_prepare":"save_prepare_error","native_save_confirm":"save_confirm_error","native_local_proof":"local_proof_error","native_share_open":"share_open_error","native_publish_tap":"publish_tap_error"}
    reason = error.reason if isinstance(error, StageStop) else typed_ui_failure.get(PHASE, "unavailable")
    return "RED: phase=" + PHASE + ";recipe=" + RECIPE + ";reason=" + reason + ";no retry or next cursor"


if __name__ == "__main__":
    try:
        if len(sys.argv) != 3:
            raise StageStop("unavailable")
        run(sys.argv[1], sys.argv[2], os.environ)
    except Exception as error:
        raise SystemExit(redacted_failure(error)) from None
