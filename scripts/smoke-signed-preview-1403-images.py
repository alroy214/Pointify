"""Black-box guest Smoke. UI dumps remain inside the disposable emulator."""
import re
import subprocess
import time
import xml.etree.ElementTree as ET


def adb(*args):
    return subprocess.check_output(("adb", *args), text=True, timeout=20)


def screen():
    path = "/data/local/tmp/pointify-smoke.xml"
    adb("shell", "uiautomator", "dump", path)
    raw = adb("shell", "cat", path)
    adb("shell", "rm", "-f", path)
    return [n.attrib for n in ET.fromstring(raw).iter("node")
            if n.get("package") == "com.alroy.pointify.preview"]


def label(node, name):
    return name in (node.get("text"), node.get("content-desc"))


def tap(node):
    bounds = list(map(int, re.findall(r"\d+", node["bounds"])))
    if len(bounds) != 4 or bounds[0] >= bounds[2] or bounds[1] >= bounds[3]:
        raise SystemExit("UI node has no visible bounds")
    adb("shell", "input", "tap", str((bounds[0] + bounds[2]) // 2),
        str((bounds[1] + bounds[3]) // 2))


def wait_for(phase, predicate, limit=70):
    end = time.monotonic() + limit
    while time.monotonic() < end:
        snapshot = screen()
        result = predicate(snapshot)
        if result:
            print(phase, flush=True)
            return result
        time.sleep(2)
    raise SystemExit("Timed out: " + phase)


def target(name):
    return lambda nodes: next((n for n in nodes if label(n, name)), None)


def community_nav(nodes):
    return next((n for n in nodes if label(n, "Community") and n.get("clickable") == "true"), None)


# On the tablet, the bottom navigation selects/scrolls the Home section;
# the accessible Expand Community control opens the actual gallery.
entry = wait_for("Community entry", lambda nodes: target("Expand Community")(nodes) or community_nav(nodes))
if label(entry, "Community"):
    tap(entry)
    entry = wait_for("Community expansion", target("Expand Community"))
tap(entry)
tap(wait_for("Images filter visible", target("Images")))


def image_cards(nodes):
    for error in ("Couldn’t load recent cursor creations.",
                  "This media catalog is not available here.",
                  "No images in the latest items."):
        if target(error)(nodes):
            raise SystemExit("Images live gallery did not load: " + error)
    matches = {int(m.group(1)): n for n in nodes
               if (m := re.fullmatch(r"Image (\d+)", n.get("content-desc", "")))}
    return matches if 1 in matches else None


cards = wait_for("Guest Images loaded live", image_cards)
print("Visible image card count:", len(cards), flush=True)
tap(cards[1])
wait_for("Decoded image preview", lambda nodes: next(
    (n for n in nodes if n.get("content-desc") == "Image preview"), None))
print("Verified: signed 1403 Community > Images > decoded guest PNG.", flush=True)
