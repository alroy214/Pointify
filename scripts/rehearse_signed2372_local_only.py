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
    # Guard every input, including keyboard and slider commands, not just tap helpers.
    if args[:2] == ("shell", "input"):
        offline()
        foreground()
    return command(("adb", "-s", SERIAL, *args))[0]


def forwarding_default(routes):
    nonforwarding = {"unreachable", "prohibit", "blackhole", "throw"}
    defaults = {"default", "0.0.0.0/0", "::/0"}
    for line in routes.splitlines():
        words = line.split()
        if not words or words[0] in nonforwarding:
            continue
        # A route may be prefixed by its explicit type, e.g. unicast default.
        if words[0] in defaults or (len(words) > 1 and words[1] in defaults):
            return True
    return False


def only_loopback_up(links):
    names = []
    for line in links.splitlines():
        if not line.strip():
            continue
        match = re.match(r"^\s*\d+:\s+([^:\s]+):\s+<[^>]+>", line)
        if match is None:
            return False
        names.append(match.group(1))
    return names == ["lo"]


def no_active_default(connectivity):
    values = re.findall(r"(?mi)^\s*Active default network:\s*(\S+)\s*$", connectivity)
    return len(values) == 1 and values[0].lower() in {"none", "null"}


def mobile_rows(listing):
    """Read only the relevant GlobalSettingsHelper keys; never print the raw dump."""
    require(0 < len(listing) <= 512000, "mobile-settings-list-unconfirmed")
    rows = {}
    for line in listing.splitlines():
        key, sep, value = line.partition("=")
        if re.fullmatch(r"mobile_data(?:[0-9]{1,10})?", key):
            require(sep and key not in rows and value in {"0", "1", "null"},
                    "mobile-settings-format-unconfirmed")
            rows[key] = value
    require(len(rows) <= 16, "mobile-settings-count")
    return rows


def mobile_settings():
    rows = mobile_rows(adb("shell", "settings", "list", "global"))
    keys = sorted(set(rows) | {"mobile_data"})
    values = {k: adb("shell", "settings", "get", "global", k).strip() for k in keys}
    require(all(v in {"0", "1", "null"} for v in values.values()),
            "mobile-settings-value-unconfirmed")
    require(all(values[k] == rows.get(k, "null") for k in keys),
            "mobile-settings-changed-during-read")
    provisioned = adb("shell", "settings", "get", "global", "device_provisioned").strip()
    provisioning = adb("shell", "settings", "get", "global", "device_provisioning_mobile_data_enabled").strip()
    require(provisioned in {"0", "1", "null"} and provisioning in {"0", "1", "null"},
            "mobile-provisioning-settings-unconfirmed")
    return values, provisioned, provisioning


def mobile_settings_off(snapshot):
    rows, _, provisioning = snapshot
    return (rows.get("mobile_data") == "0" and all(v == "0" for v in rows.values())
            and provisioning == "0")


def mobile_observation(snapshot):
    # Only validated values and counts; never subscription identifiers or a raw dump.
    rows, provisioned, provisioning = snapshot
    return ("global=" + rows.get("mobile_data", "null")
            + ";per-sub-values=" + (",".join(v for k, v in sorted(rows.items()) if k != "mobile_data") or "none")
            + ";device-provisioned=" + provisioned + ";provisioning-data=" + provisioning)


def radio_observation(registry, report=False):
    # API35 TelephonyRegistry exposes current per-phone state before its history logs.
    # Require a real radio-off/disconnected notification, not a missing/unavailable one.
    require(0 < len(registry) <= 4000000, "telephony-registry-size")
    sections = registry.split("last known state:")
    require(len(sections) == 2 and "local logs:" in sections[1], "telephony-registry-layout")
    current = sections[1].split("local logs:", 1)[0]
    phones = re.findall(r"(?m)^[ \t]*Phone Id=[ \t]*([0-9]{1,2})[ \t]*$", current)
    radio = re.findall(r"(?m)^[ \t]*mRadioPowerState=[ \t]*([012])[ \t]*$", current)
    user = re.findall(r"(?m)^[ \t]*mUserMobileDataState=[ \t]*(true|false)[ \t]*$", current)
    data = re.findall(r"(?m)^[ \t]*mDataConnectionState=[ \t]*(-1|[0-5])[ \t]*$", current)
    counts = [len(re.findall(r"(?m)^[ \t]*" + field + "=", current)) for field in
              ("Phone Id", "mRadioPowerState", "mUserMobileDataState", "mDataConnectionState")]
    if not (0 < len(phones) <= 4 and len(set(phones)) == len(phones) and len(radio) == 1
            and len(user) == len(data) == len(phones) and counts == [len(phones), 1, len(phones), len(phones)]):
        if report:
            print("stage1-registry-pattern-unconfirmed=phone/radio/user/connection-counts:"
                  + ",".join(map(str, counts)), flush=True)
        raise Stop("telephony-registry-fields-unconfirmed")
    return radio[0], user, data, phones


def radio_off(observation):
    radio, user, data, _ = observation
    return radio == "0" and all(v == "false" for v in user) and all(v == "0" for v in data)


def service_data_off(phone_dump, phone_ids, report=False):
    # API35 DataSettingsManager.dump() supplies the service's actual user and internet
    # data states. Require one exact record per phone, not merely a zero settings flag.
    require(0 < len(phone_dump) <= 4000000, "telephony-service-size")
    matches = re.findall(r"(?m)^[ \t]*DataSettingsManager-([0-9]{1,2}):[ \t]*\n"
                         r"[ \t]+mIsDataEnabled=(true|false)[ \t]*\n"
                         r"[ \t]+isDataEnabled\(internet\)=(true|false)[ \t]*\n"
                         r"[ \t]+isDataEnabled\(mms\)=(true|false)[ \t]*\n"
                         r"[ \t]+isUserDataEnabled=(true|false)[ \t]*$", phone_dump)
    headers = re.findall(r"(?m)^[ \t]*DataSettingsManager-[^\r\n]*:", phone_dump)
    if not (len(headers) == len(matches) == len(phone_ids) and {m[0] for m in matches} == set(phone_ids)):
        if report:
            print("stage1-service-pattern-unconfirmed=phones:" + str(len(phone_ids))
                  + ";headers:" + str(len(headers)) + ";records:" + str(len(matches)), flush=True)
        raise Stop("telephony-service-fields-unconfirmed")
    off = all(m[1:] == ("false",) * 4 for m in matches)
    if report and not off:
        columns = [",".join(m[i] for m in matches) for i in range(1, 5)]
        print("stage1-service-unconfirmed=overall:" + columns[0] + ";internet:" + columns[1]
              + ";mms:" + columns[2] + ";user:" + columns[3], flush=True)
    return off


def prepare_offline():
    # Called only after hosted-runner, single disposable emulator, user 0 and absent
    # app have been verified. Never run these settings edits on a physical device.
    adb("shell", "cmd", "connectivity", "airplane-mode", "enable")
    adb("shell", "svc", "wifi", "disable")
    before = mobile_settings()
    print("stage1-mobile-before=" + mobile_observation(before), flush=True)
    adb("shell", "svc", "data", "disable")
    # API35 GlobalSettingsHelper uses suffixed keys on multiple SIMs; the async
    # service command alone can leave the base key absent/stale. Explicitly disable
    # the real emulator settings, including existing per-subscription keys and the
    # provisioning data setting (do not alter provisioning state itself). This is
    # only a prerequisite; radio, service, connection and route witnesses follow.
    keys = set(before[0]) | set(mobile_rows(adb("shell", "settings", "list", "global")))
    for key in sorted(keys):
        adb("shell", "settings", "put", "global", key, "0")
    adb("shell", "settings", "put", "global", "device_provisioning_mobile_data_enabled", "0")
    adb("shell", "svc", "data", "disable")
    end = time.monotonic() + 25
    while True:
        try:
            offline()
            print("stage1-mobile-after=" + mobile_observation(mobile_settings()), flush=True)
            print("stage1-telephony=service-data-false-radio-off-all-phones-disconnected", flush=True)
            return
        except Stop as exc:
            if time.monotonic() >= end:
                raise Stop(str(exc)) from None
            time.sleep(.5)


def offline():
    require(adb("shell", "settings", "get", "global", "airplane_mode_on").strip() == "1",
            "airplane-mode-not-on")
    require(adb("shell", "settings", "get", "global", "wifi_on").strip() == "0",
            "wifi-not-off")
    mobile = mobile_settings()
    if not mobile_settings_off(mobile):
        print("stage1-mobile-unconfirmed=" + mobile_observation(mobile), flush=True)
        raise Stop("data-not-off")
    radio = radio_observation(adb("shell", "dumpsys", "telephony.registry"), report=True)
    if not radio_off(radio):
        print("stage1-radio-unconfirmed=power:" + radio[0] + ";user-data:" + ",".join(radio[1])
              + ";connection:" + ",".join(radio[2]), flush=True)
        raise Stop("telephony-radio-or-data-not-off")
    require(service_data_off(adb("shell", "dumpsys", "phone"), radio[3], report=True),
            "telephony-service-data-not-off")
    for family in ("-4", "-6"):
        routes = adb("shell", "ip", family, "route", "show", "table", "all")
        require(not forwarding_default(routes), "default-network-route-present-" + family)
    # No live non-loopback interface, including Ethernet, VPN/TUN, or a host bridge.
    # Even a route to a non-default destination must not escape the emulator.
    require(only_loopback_up(adb("shell", "ip", "-o", "link", "show", "up")),
            "nonloopback-interface-up-or-unconfirmed")
    require(no_active_default(adb("shell", "dumpsys", "connectivity")),
            "active-default-network-or-unconfirmed")
    require(adb("shell", "settings", "get", "secure", "always_on_vpn_app").strip() == "null",
            "always-on-vpn-present-or-unconfirmed")


def package_absent(listing):
    names = listing.splitlines()
    return bool(names) and "package:android" in names and all(
        re.fullmatch(r"package:[A-Za-z0-9_.]+", line) for line in names
    ) and "package:" + PACKAGE not in names


def resumed_pointify(activities):
    records = re.findall(
        r"(?m)^\s*(?:topResumedActivity|mResumedActivity)\s*[:=]\s*(.*?)\s*$", activities
    )
    live = [record for record in records if record != "null"]
    target = re.escape(PACKAGE + "/com.alroy.pointify.MainActivity")
    # Agree across all reported resumed records; a native node behind another
    # activity or another resumed task must never qualify as foreground.
    return bool(live) and all(
        re.match(r"^ActivityRecord\{[^\s{}]+\s+u0\s+" + target + r"(?:\s|\})", record)
        for record in live
    )


def foreground():
    require(resumed_pointify(adb("shell", "dumpsys", "activity", "activities")),
            "pointify-foreground-resumed-unconfirmed")


def verify_signer_output(certs):
    # The older publisher prints Signer #1; newer apksigner names the scheme.
    # AOSP Build Tools 37.0.0 actually verifies this exact APK as a single
    # V3.0 Signer without an SDK range suffix. Preserve the known ranged
    # label, but never count both label variants as independent identities.
    # Require the tool's verbose success and signer count independently of
    # the digest rows. Reject arbitrary, malformed, source-stamp or extra rows.
    require(type(certs) is str and 0 < len(certs) <= 16384, "apk-signer-output-size")
    lines = certs.splitlines()
    require(lines.count("Verifies") == 1, "apk-signer-verify-unconfirmed")
    counts = [line for line in lines if line.startswith("Number of signers")]
    require(counts == ["Number of signers: 1"], "apk-signer-count")
    known = {"Signer #1", "V2 Signer:", "V3.0 Signer:",
             "V3.0 Signer: (minSdkVersion=24, maxSdkVersion=2147483647)"}
    actual = {}
    for line in lines:
        if "certificate SHA-256 digest" not in line:
            continue
        match = re.fullmatch(r"(.+) certificate SHA-256 digest: ([0-9a-fA-F]{64})", line)
        require(match is not None and match[1] in known, "apk-signer-format-or-duplicate")
        slot = match[1].split(" (minSdkVersion=", 1)[0]
        require(slot not in actual, "apk-signer-format-or-duplicate")
        actual[slot] = match[2].lower()
    require(bool(actual), "apk-signer-digest-missing")
    require(set(actual.values()) == {CERT_SHA}, "apk-signing-certificate")


def verify_apk(apk, apksigner):
    require(apk.is_file() and apk.stat().st_size == APK_BYTES, "apk-size")
    require(hashlib.sha256(apk.read_bytes()).hexdigest() == APK_SHA, "apk-digest")
    certs, _ = command((apksigner, "verify", "--verbose", "--print-certs", str(apk)), timeout=60)
    verify_signer_output(certs)
    print("stage1-signer=exact-one-verified-pinned-certificate", flush=True)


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
    foreground()
    adb("shell", "uiautomator", "dump", "--compressed", "/sdcard/stage1-local.xml")
    raw = adb("shell", "cat", "/sdcard/stage1-local.xml")
    foreground()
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
    if long:
        adb("shell", "input", "swipe", x, y, x, y, "760")
    else:
        adb("shell", "input", "tap", x, y)
    time.sleep(.4)


def scroll(direction):
    # The exact editor detail Column starts after the 16dp horizontal padding.
    start, end = (1420, 910) if direction == "down" else (910, 1420)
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


def exact(root, key, value):
    return [n for n in native(root) if n.get(key) == value]


def direct_button(root, key, value):
    nodes = exact(root, key, value)
    require(len(nodes) <= 1, "duplicate-card-witness")
    if len(nodes) != 1:
        return None
    node = nodes[0]
    return node if node.get("clickable") == "true" and node.get("enabled") == "true" else None


def library_context(root):
    # StudioLibraryScreen has a Pointers heading, Edit new cursor control and
    # selected MyDesigns tab. All/Favorites/Home/editor are not this context.
    headers = [n for n in exact(root, "text", "Pointers")
               if n.get("clickable") != "true"]
    tab = action(root, "My designs")
    return (len(headers) == 1 and tab is not None and tab.get("selected") == "true"
            and action(root, "Edit new cursor") is not None
            and action(root, "Save") is None and not find(root, "Save your design")
            and not exact(root, "text", "Make it yours"))


def empty_library(root):
    return (library_context(root) and len(exact(root, "text", "Nothing here yet")) == 1
            and len(exact(root, "text", "Save a pointer from Customize or import a design.")) == 1
            and not any(n.get("content-desc", "").startswith("Choose ") for n in native(root)))


def named_card(root):
    if not library_context(root) or exact(root, "text", "Nothing here yet"):
        return None
    # PointerTile source: image button Choose <name>, separately clickable
    # title, overflow Actions for <name>, and named favorite in the tile footer.
    # Demand one persisted card (the library was previously empty), not a title
    # in an editor draft/dialog or a label elsewhere on screen.
    choices = [n for n in native(root) if n.get("content-desc", "").startswith("Choose ")]
    require(len(choices) <= 1, "unexpected-library-card-count")
    choose = direct_button(root, "content-desc", "Choose " + TITLE)
    name = direct_button(root, "text", TITLE)
    menu = direct_button(root, "content-desc", "Actions for " + TITLE)
    favorites = [direct_button(root, "content-desc", caption) for caption in
                 ("Favorite " + TITLE, "Remove " + TITLE + " from favorites")]
    favorites = [node for node in favorites if node is not None]
    require(len(favorites) <= 1, "ambiguous-favorite-witness")
    if choose is None or name is None or menu is None or len(favorites) != 1:
        return None
    favorite = favorites[0]
    require(len({choose, name, menu, favorite}) == 4 and choices == [choose],
            "distinct-card-context-unconfirmed")
    cl, ct, cr, cb = box(choose)
    ml, mt, mr, mb = box(menu)
    nl, nt, nr, nb = box(name)
    fl, ft, fr, fb = box(favorite)
    require(cl <= ml < mr <= cr and ct <= mt < mb <= cb
            and cl - 16 <= nl < nr <= cr + 16 and cl - 16 <= fl < fr <= cr + 16
            and nt >= cb - 8 and ft >= cb - 8 and nr <= fl + 8
            and max(nt, ft) < min(nb, fb) and max(nt, ft) - cb <= 80,
            "named-card-geometric-context-unconfirmed")
    return choose


def editor_context(root):
    return (len(exact(root, "text", "Make it yours")) == 1
            and action(root, "Save") is not None and not library_context(root)
            and not find(root, "Save your design"))


def open_library():
    root = body()
    options = [n for n in find(root, "Pointers") if n.get("clickable") == "true"]
    require(options, "pointers-navigation-unavailable")
    bottom = max(options, key=lambda n: box(n)[1])
    touch(bottom, long=True)
    observe(lambda tree: True if action(tree, "Edit new cursor") is not None else None,
            "library-unconfirmed")
    tap_caption("My designs")
    observe(lambda tree: True if library_context(tree) else None, "my-designs-context-unconfirmed")


def launch():
    offline()
    adb("shell", "am", "start", "-W", "-n", PACKAGE + "/com.alroy.pointify.MainActivity")
    foreground()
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
    require(adb("shell", "am", "get-current-user").strip() == "0", "current-user-not-zero")
    require(package_absent(adb("shell", "pm", "list", "packages", "--user", "0")),
            "fresh-package-absence-unconfirmed")
    adb("shell", "wm", "size", "1080x1920")
    adb("shell", "wm", "density", "320")
    adb("shell", "settings", "put", "secure", "show_ime_with_hard_keyboard", "0")
    prepare_offline()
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
    require(empty_library(body()), "fresh-my-designs-not-proven-empty")
    tap_caption("Edit new cursor")
    observe(lambda tree: True if editor_context(tree) else None, "new-editor-context-unconfirmed")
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
    row = observe(named_card, "unique-named-saved-card-absent")
    print("stage1: exact named tile in selected My designs; editor Save absent before choose", flush=True)
    touch(row)
    observe(lambda tree: True if editor_context(tree) else None, "saved-editor-not-open")
    verify_recipe()
    offline()
    adb("shell", "am", "force-stop", PACKAGE)
    print("stage1: native local save and force-stop/reopen exact recipe verified; NO account or remote action", flush=True)


def self_test():
    heading = "Verifies\nNumber of signers: 1\n"
    fieldname = " certificate SHA-256 digest: "
    legacy = "Signer #1" + fieldname + CERT_SHA + "\n"
    v2 = "V2 Signer:" + fieldname + CERT_SHA + "\n"
    v3 = "V3.0 Signer: (minSdkVersion=24, maxSdkVersion=2147483647)" + fieldname + CERT_SHA + "\n"
    actual_v3 = "V3.0 Signer:" + fieldname + CERT_SHA + "\n"
    for valid in (legacy, v2, v3, v2 + v3, actual_v3):
        verify_signer_output(heading + valid)
    for invalid, reason in (
            (heading + legacy.replace(CERT_SHA, "0" * 64), "apk-signing-certificate"),
            (heading + v2 + v3.replace(CERT_SHA, "0" * 64), "apk-signing-certificate"),
            (heading + actual_v3.replace(CERT_SHA, "0" * 64), "apk-signing-certificate"),
            (heading + actual_v3 + actual_v3, "apk-signer-format-or-duplicate"),
            (heading + actual_v3 + v3, "apk-signer-format-or-duplicate"),
            (heading + legacy + legacy, "apk-signer-format-or-duplicate"),
            (heading + legacy + legacy.replace("#1", "#2"), "apk-signer-format-or-duplicate"),
            (heading + v3.replace("minSdkVersion=24", "minSdkVersion=28"), "apk-signer-format-or-duplicate"),
            (heading + legacy.replace("Signer #1", "Source Stamp Signer:"), "apk-signer-format-or-duplicate"),
            (heading + legacy.replace(CERT_SHA, CERT_SHA[:-1]), "apk-signer-format-or-duplicate"),
            (heading + legacy.replace("certificate", "public key"), "apk-signer-digest-missing"),
            (heading.replace(": 1", ": 2") + legacy, "apk-signer-count"),
            (heading + "Number of signers: 1\n" + legacy, "apk-signer-count"),
            (legacy, "apk-signer-verify-unconfirmed")):
        try:
            verify_signer_output(invalid)
            raise AssertionError("unsafe signer fixture accepted")
        except Stop as exc:
            require(str(exc) == reason, "fixture-signer-rejection")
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
    require(not forwarding_default("local 127.0.0.1 dev lo table local\nunreachable default table 97"),
            "fixture-no-forwarding-default")
    require(forwarding_default("default via 10.0.2.2 dev eth0 table 100"), "fixture-ipv4-default")
    require(forwarding_default("unicast ::/0 dev tun0 table 101"), "fixture-ipv6-default")
    require(only_loopback_up("1: lo: <LOOPBACK,UP,LOWER_UP> mtu 65536"), "fixture-loopback")
    require(not only_loopback_up("1: lo: <UP> mtu 65536\n2: eth0: <UP> mtu 1500"), "fixture-ethernet")
    require(not only_loopback_up("1: lo: <UP> mtu 65536\n3: tun0: <UP> mtu 1500"), "fixture-vpn")
    require(not only_loopback_up(""), "fixture-link-unconfirmed")
    require(no_active_default("Active default network: none\n"), "fixture-no-active-network")
    require(not no_active_default("Active default network: 100\n"), "fixture-active-network")
    require(mobile_rows("mobile_data=0\nmobile_data1=1\nmobile_data_always_on=1\n") ==
            {"mobile_data": "0", "mobile_data1": "1"}, "fixture-mobile-keys")
    require(not mobile_settings_off(({"mobile_data": "null", "mobile_data1": "0"}, "1", "null")),
            "fixture-global-absence-not-off")
    require(not mobile_settings_off(({"mobile_data": "0", "mobile_data1": "1"}, "1", "0")),
            "fixture-active-sub-not-off")
    require(not mobile_settings_off(({"mobile_data": "0"}, "0", "1")), "fixture-provision-data-on")
    require(mobile_settings_off(({"mobile_data": "0", "mobile_data1": "0"}, "0", "0")),
            "fixture-mobile-all-off")
    registry = ("last known state:\n Phone Id=0\n mUserMobileDataState= false\n"
                " mDataConnectionState=0\n mRadioPowerState=0\nlocal logs:\n")
    require(radio_off(radio_observation(registry)), "fixture-radio-off")
    for old, new in (("mRadioPowerState=0", "mRadioPowerState=1"),
                     ("mRadioPowerState=0", "mRadioPowerState=2"),
                     ("mDataConnectionState=0", "mDataConnectionState=-1"),
                     ("mDataConnectionState=0", "mDataConnectionState=2"),
                     ("mUserMobileDataState= false", "mUserMobileDataState= true")):
        require(not radio_off(radio_observation(registry.replace(old, new))), "fixture-radio-not-off")
    service = ("DataSettingsManager-0:\n  mIsDataEnabled=false\n  isDataEnabled(internet)=false\n"
               "  isDataEnabled(mms)=false\n  isUserDataEnabled=false\n")
    require(service_data_off(service, ["0"]), "fixture-service-off")
    require(not service_data_off(service.replace("isDataEnabled(internet)=false", "isDataEnabled(internet)=true"), ["0"]),
            "fixture-service-data-on")
    for malformed, fn in (("mobile_data=0\nmobile_data=1\n", mobile_rows),
                          ("mobile_data=unknown\n", mobile_rows),
                          (registry.replace("mRadioPowerState=0", ""), radio_observation),
                          (registry + "last known state:", radio_observation),
                          (registry.replace("mDataConnectionState=0", "mDataConnectionState=0\nmDataConnectionState=bad"), radio_observation),
                          (service + "DataSettingsManager-0:\n", lambda raw: service_data_off(raw, ["0"])),
                          (service.replace("isUserDataEnabled=false", ""), lambda raw: service_data_off(raw, ["0"]))):
        try:
            fn(malformed)
            raise AssertionError("unconfirmed mobile/telephony fixture accepted")
        except Stop:
            pass
    require(package_absent("package:android\npackage:com.alroy.pointify.preview.other\n"), "fixture-fresh")
    require(not package_absent("package:android\npackage:" + PACKAGE + "\n"), "fixture-installed")
    require(not package_absent(""), "fixture-package-list-unconfirmed")
    resumed = "topResumedActivity=ActivityRecord{ab123 u0 " + PACKAGE + "/com.alroy.pointify.MainActivity t42}"
    require(resumed_pointify(resumed), "fixture-resumed")
    require(not resumed_pointify(resumed.replace("u0", "u10")), "fixture-wrong-user")
    require(not resumed_pointify(resumed + "\nmResumedActivity: ActivityRecord{ac456 u0 com.android.settings/.Settings t43}"),
            "fixture-other-resumed-activity")
    require(not resumed_pointify(""), "fixture-resumed-unconfirmed")
    root = ET.Element("hierarchy")
    node("Pointers", "android.widget.TextView", "[20,100][500,150]")
    node("My designs", "android.widget.Button", "[20,160][350,230]", clickable="true", selected="true")
    node("Edit new cursor", "android.widget.Button", "[350,160][800,230]", clickable="true")
    empty = node("Nothing here yet", "android.widget.TextView", "[20,250][500,300]")
    hint = node("Save a pointer from Customize or import a design.", "android.widget.TextView", "[20,305][900,360]")
    require(empty_library(root), "fixture-empty-my-designs")
    root.remove(empty)
    root.remove(hint)
    choose = node("", "android.widget.Button", "[20,400][500,650]", clickable="true",
                  **{"content-desc": "Choose " + TITLE})
    node(TITLE, "android.widget.Button", "[20,660][400,720]", clickable="true")
    node("", "android.widget.Button", "[420,410][490,490]", clickable="true",
         **{"content-desc": "Actions for " + TITLE})
    node("", "android.widget.Button", "[420,660][490,720]", clickable="true",
         **{"content-desc": "Favorite " + TITLE})
    require(named_card(root) is choose, "fixture-unique-card")
    require(not empty_library(root), "fixture-no-longer-empty")
    draft = node("Save", "android.widget.Button", "[20,750][500,810]", clickable="true")
    require(named_card(root) is None, "fixture-editor-draft-rejected")
    root.remove(draft)
    extra = node("", "android.widget.Button", "[520,400][1000,650]", clickable="true",
                 **{"content-desc": "Choose Other"})
    try:
        named_card(root)
        raise AssertionError("multiple cards accepted")
    except Stop:
        pass
    root.remove(extra)
    print("stage1 synthetic locator and safety contract passed; no emulator or remote access", flush=True)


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
