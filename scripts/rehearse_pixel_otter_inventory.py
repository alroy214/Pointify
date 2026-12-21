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
    "github_after_submit", "native_owner_receipt", "session_finished", "private_input_cleanup",
})
REASONS = frozenset({
    "unavailable", "adb_exit", "adb_deadline", "owner_state_unproven",
    "existing_local_inventory_missing_or_ineligible", "existing_design_control_unconfirmed",
    "existing_owner_receipt_conflict", "existing_owner_receipt_unavailable",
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


def publish_existing(name):
    if name not in ("Mint Frame", "Amber Cut", "Ivory Tide"):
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
    tap_action(nearest_action(same_screen(lambda t: bool(find(t, "My designs"))),
                              "My designs", "existing designs filter"), "open existing My designs")
    mark("native_editor_open")
    card = None
    for move in (None, "down", "down", "down", "down"):
        if move is not None:
            swipe(move)
        tree = body()
        if find(tree, name):
            card = nearest_action(tree, name, "exact existing design")
            break
    if card is None:
        return "not_performed_missing"
    tap_action(card, "open existing cursor without editing")
    mark("native_share_open")
    editor_screen = same_screen(lambda t: bool(find(t, "Publish") or find(t, "Share")))
    if find(editor_screen, "Publish"):
        action = nearest_action(editor_screen, "Publish", "native editor Publish")
    else:
        tap_action(nearest_action(editor_screen, "Share", "native editor Share"), "open ordinary Share menu")
        tree = same_screen(lambda t: bool(find(t, "Share to Community")))
        action = nearest_action(tree, "Share to Community", "Share to Community menu action")
    # Preview 6130's approved exact menu action calls
    # publishExplicitOwnedShape in the background. Do not expect or simulate
    # a second consent dialog, tap Retry, or resubmit after an uncertain result.
    print(f"Submitting the single native Community action: {name}.", flush=True)
    mark("native_publish_tap")
    tap_action(action, "one approved native publication submission")
    return "publish_tapped_once"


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
    try:
        mark("private_pipe_setup")
        create = native + " sh -c 'umask 077; set -euC; mkdir -p files; cat > " + private_input + "'"
        adb("shell", "-T", create, data=json.dumps({"email": email, "password": password}).encode("ascii"),
            phase="one private native sign-in input transfer")
        del email, password
        mark("instrument_start")
        signed_in = adb("shell", "am", "instrument", "-w", "-r", "-e", "class",
                        "'com.alroy.pointify.PreviewMintFrameOwnerDiagnosticTest#signInAndCreateThreeApprovedNativeCursorDesigns'",
                        "com.alroy.pointify.preview.test/androidx.test.runner.AndroidJUnitRunner", timeout=55)
        if len(signed_in) > 32768 or not re.search(rb"(?m)^INSTRUMENTATION_CODE: -1\r?$", signed_in) or not re.search(
            rb"(?m)^OK \(1 test\)\r?$", signed_in
        ):
            raise StageStop("instrument_auth_unavailable")
        print("pointify-native-three-approved-designs-created", flush=True)
        statuses = []
        for code, name in (("MINT", "Mint Frame"), ("AMBER", "Amber Cut"), ("IVORY", "Ivory Tide")):
            mark("native_ui_submit", code)
            status = publish_existing(name)
            statuses.append(status)
            print("pointify-existing-native-action=" + code + ";status=" + status, flush=True)
        if "not_performed_missing" in statuses:
            raise StageStop("existing_design_control_unconfirmed")
    finally:
        adb("shell", "-T", native + " rm -f " + private_input, phase="remove own ephemeral sign-in input")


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
