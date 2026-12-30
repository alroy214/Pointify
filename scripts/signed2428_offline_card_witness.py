"""Local-only signed2428 synthetic diagnostic; no owner, network, Share, Publish,
provider, private backup, or live candidate. Inert until exact reviewed trigger.
"""
import os,sys,re,time,hashlib,json
from dataclasses import asdict
from pathlib import Path
import xml.etree.ElementTree as ET
sys.path.insert(0,str(Path.cwd()/'reviewed-qa'/'scripts'))
import rehearse_signed2372_local_only as proof
from card_selector_proposal import exact_candidate_card
from masked_card_predicates import classify
PACKAGE=proof.PACKAGE
APK_SHA='9d78bde4f37b4d1a2c832ffe7c080c9e53b6faf83f416fdcdc6338c5c0809c69'
APK_BYTES=6441713
TITLE='QA Offline Semantic 2428 '+os.environ.get('GITHUB_RUN_ID','')
SHAPE,FILL,OUTLINE='Cross','4C8DFF','E5A446'
GEOMETRY=proof.GEOMETRY
DUMP='/data/local/tmp/pointify-offline-semantic.xml'
native,find,action,box,tags=proof.native,proof.find,proof.action,proof.box,proof.tags
require=need=proof.require
Stop=proof.Stop
device=None

class OfflineDevice:
    def __init__(self):
        output,_=proof.command(('adb','devices'))
        rows=[s.split() for s in output.splitlines()[1:] if s.strip()]
        need(len(rows)==1 and len(rows[0])==2 and rows[0][1]=='device' and re.fullmatch(r'emulator-[0-9]+',rows[0][0]),'single-emulator-required')
        self.serial=proof.SERIAL=rows[0][0]
        need(self.adb('shell','getprop','ro.kernel.qemu').strip()=='1','not-emulator')
        need(self.adb('shell','am','get-current-user').strip()=='0','not-user-zero')
        need(self.adb('shell','id','-u').strip()=='2000','ordinary-shell-required')
        need(not self.adb('forward','--list').strip() and not self.adb('reverse','--list').strip(),'unexpected-forwarding')
    def adb(self,*args,timeout=30):
        if args[:2] in (('shell','input'),('shell','am')) and args[2] in ('start','force-stop'):
            proof.offline()
        if args[:2]==('shell','input'):
            proof.offline()
            self.foreground()
        if args[0]=='install':proof.offline()
        return proof.command(('adb','-s',self.serial,*args),timeout=timeout)[0]
    def foreground(self):
        need(proof.resumed_pointify(self.adb('shell','dumpsys','activity','activities')),'foreground-unconfirmed')
    def body(self):
        proof.offline()
        self.foreground()
        try:
            self.adb('shell','uiautomator','dump','--compressed',DUMP)
            raw=self.adb('shell','cat',DUMP)
            need(0<len(raw)<=512000,'tree-size')
            tree=ET.fromstring(raw)
            need(native(tree) and not find(tree,'My profile'),'guest-foreground-required')
            self.foreground()
            proof.offline()
            return tree
        finally:
            self.adb('shell','rm','-f',DUMP)
def ime_shown(device):
    proof.offline(); device.foreground()
    raw = device.adb('shell','dumpsys','input_method')
    proof.offline()
    m = re.search(r'\bmInputShown=(true|false)\b',raw)
    need(m is not None, 'ime-state-unconfirmed')
    return m.group(1) == 'true'


def adb(*args):
    if args[:2]==('shell','input'): device.foreground()
    return device.adb(*args)

def body():
    return device.body()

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


def hide_editor_ime(reason):
    # Back dismisses the dialog when the IME is already hidden. Only use it
    # for a verified visible keyboard, and require the intended dialog again.
    if ime_shown(device):
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        time.sleep(.6)
    need(not ime_shown(device), reason)


def hex_field(root):
    edits = [n for n in native(root) if n.get("class") == "android.widget.EditText"]
    matches = [n for n in edits if any(re.fullmatch(r"#?[0-9A-Fa-f]{6}", v) for v in tags(n))]
    return matches[0] if len(matches) == 1 else None


def set_color(caption, hex_value):
    tap_caption(caption)
    # Exact source supplies HEX, RGB fields. The exact hex field and unique
    # Apply color control must be present together before any field mutation.
    root = body()
    edit = hex_field(root)
    require(edit is not None and action(root, "Apply color") is not None, "hex-field-unconfirmed")
    enter_text(edit, hex_value)
    hide_editor_ime("color-ime-still-visible")
    def confirm_color(tree):
        edit = hex_field(tree)
        return action(tree, "Apply color") if edit is not None and (
            hex_value in tags(edit) or "#" + hex_value in tags(edit)) else None
    touch(observe(confirm_color, "apply-exact-color-dialog-unavailable"))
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


def shape_editor_viewport(root):
    # Actual signed2372 guest Run52474333126. The top bar, selected Customize
    # nav and editor ScrollView survive scrolling; editor body title can leave view.
    parents = proof.parent_map(root)
    top = [n for n in exact(root, "text", "Customize")
           if box(n) == (434,84,646,140) and n.get("clickable") == "false"]
    back = action(root, "Back")
    nav = studio_nav(root)
    if (len(top) != 1 or back is None or box(back) != (8,64,104,160) or nav is None
            or any(n.get("selected") != ("true" if i == 2 else "false")
                   for i,n in enumerate(nav))):
        return None
    bar = parents.get(top[0])
    if (bar is None or box(bar) != (0,0,1080,176) or parents.get(back) is not bar
            or box(parents.get(nav[0])) != (32,1708,1046,1852)):
        return None
    if any(find(root,label) for label in ("Save your design","Publish cursor","My profile","Sign in","Edit new cursor","Apply color")):
        return None
    views = [n for n in native(root) if n.get("class") == "android.widget.ScrollView"
             and box(n) == (0,176,1080,1688) and n.get("enabled") == "true"
             and n.get("clickable") == "false"]
    return views[0] if len(views) == 1 else None


def shape_inside(node, container, parents):
    while node is not None:
        if node is container:
            return True
        node = parents.get(node)
    return False


def shape_control(root):
    view = shape_editor_viewport(root)
    if view is None:
        return None
    parents = proof.parent_map(root)
    headings = [n for n in exact(root,"text","Shape") if n.get("class") == "android.widget.TextView"
                and n.get("clickable") == "false"]
    require(len(headings) <= 1,"ambiguous-shape-heading")
    if not headings:
        return None
    group = parents.get(headings[0])
    if (group is None or group.get("class") != "android.view.View" or box(group) is None
            or group.get("clickable") != "false" or not shape_inside(group,view,parents)):
        return None
    peers = []
    for label in (SHAPE,"Diamond","Triangle"):
        nodes = [n for n in exact(root,"text",label) if n.get("class") == "android.widget.TextView"]
        require(len(nodes) <= 1,"ambiguous-shape-label-"+label)
        if not nodes:
            return None
        target = parents.get(nodes[0])
        if (target is None or parents.get(target) is not group or action(root,label) is not target
                or target.get("class") != "android.view.View"
                or target.get("enabled") != "true" or target.get("clickable") != "true"
                or target.get("long-clickable") != "false" or target.get("checkable") != "true"
                or target.get("checked") not in ("true","false") or box(target) is None):
            return None
        peers.append(target)
    require(len(set(peers)) == 3,"ambiguous-shape-peers")
    # The observed Shape group is a single-choice checkable chip set, not
    # selected semantics. Every other visible checkable peer must be unchecked.
    if any(n.get("checked") != "false" for n in group if n is not peers[0]
           and n.get("checkable") == "true" and box(n) is not None):
        return None
    return peers[0]


def selected_shape(root):
    n = shape_control(root)
    return True if n is not None and n.get("checked") == "true" else None


def shape_scroll_allowed(root, direction):
    view = shape_editor_viewport(root)
    require(view is not None and direction in ("up","down"),"shape-editor-scroll-context")
    parents = proof.parent_map(root)
    # Use the exact existing approved 420ms left-inset swipe. The guest witness
    # proved these coordinates lie in the editor; reject intersecting controls.
    for n in native(root):
        if n is view or not shape_inside(n,view,parents):
            continue
        l,t,r,b = box(n)
        if (n.get("clickable") == "true" or n.get("long-clickable") == "true"
                or n.get("checkable") == "true"
                or n.get("class") in ("android.widget.SeekBar","android.widget.EditText")):
            require(not (l <= 20 < r and max(t,910) < min(b,1420)),
                    "shape-scroll-intersects-control")


def locate_selected_shape(reason):
    # Preserve bounded re-exposure after color/slider operations. Search toward
    # the top first from lower recipe controls, then down from the top if needed.
    # No second shape tap, no changed recipe, no blind scroll outside this editor.
    for move in (None,) + ("up",)*12 + ("down",)*7:
        root = body()
        if move:
            shape_scroll_allowed(root,move)
            scroll(move)
            root = body()
        require(shape_editor_viewport(root) is not None,"shape-editor-context-unconfirmed")
        target = shape_control(root)
        if target is not None:
            require(target.get("checked") == "true",reason)
            return
    raise Stop(reason)


def verify_recipe():
    locate_selected_shape("shape-not-selected")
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


def nearest_nav_action(node, parents):
    # Selected StudioNavigation tabs are enabled/long-clickable, but Android
    # reports clickable=false. They are structural witnesses only.
    for _ in range(4):
        if node is None or node.get("package") != PACKAGE:
            break
        if (node.get("clickable") == "true" or node.get("long-clickable") == "true"
                or node.get("selected") == "true"):
            if (node.get("enabled") == "true" and node.get("long-clickable") == "true" and box(node)
                    and (node.get("clickable") == "true" or
                         (node.get("clickable") == "false" and node.get("selected") == "true"))):
                return node
            break
        node = parents.get(node)
    return None


def nav_action(root, caption):
    parents = proof.parent_map(root)
    candidates = {target for node in find(root, caption)
                  if (target := nearest_nav_action(node, parents)) is not None}
    need(len(candidates) <= 1, "ambiguous-verified-studio-nav")
    return next(iter(candidates), None)


def studio_nav(root):
    nodes = [nav_action(root, caption) for caption in ("Home", "Pointers", "Customize", "Settings")]
    if any(node is None for node in nodes) or len(set(nodes)) != 4:
        return None
    parents = proof.parent_map(root)
    parent = parents.get(nodes[0])
    if parent is None or parent.get("package") != PACKAGE or any(parents.get(n) is not parent for n in nodes):
        return None
    if sum(n.get("selected") == "true" for n in nodes) > 1:
        return None
    boxes = [box(node) for node in nodes]
    row = (max(b[1] for b in boxes) < min(b[3] for b in boxes)
           and all(a[2] <= b[0] or b[2] <= a[0] for i, a in enumerate(boxes) for b in boxes[i+1:]))
    rail = (max(b[0] for b in boxes) < min(b[2] for b in boxes)
            and all(a[3] <= b[1] or b[3] <= a[1] for i, a in enumerate(boxes) for b in boxes[i+1:]))
    return nodes if row or rail else None


def library_nav(root):
    nodes = studio_nav(root)
    # Never use a non-clickable structural witness as the account departure
    # action; the existing actual Pointers long-click protection is retained.
    return nodes[1] if nodes is not None and nodes[1].get("clickable") == "true" else None


def filter_action(root, caption):
    # Run52469155509 before/after proves selected filters clickable=false.
    # Preserve uniqueness, no intervening action, and selected-only allowance.
    parents = proof.parent_map(root)
    candidates = set()
    for node in find(root, caption):
        for _ in range(4):
            if node is None or node.get("package") != PACKAGE:
                break
            click = node.get("clickable")
            selected = node.get("selected")
            long = node.get("long-clickable")
            if click == "true" or long == "true" or selected == "true":
                if (node.get("enabled") == "true" and box(node) and long == "false"
                        and ((selected == "true" and click in ("true", "false"))
                             or (selected == "false" and click == "true"))):
                    candidates.add(node)
                break
            node = parents.get(node)
    need(len(candidates) <= 1, "ambiguous-library-filter")
    return next(iter(candidates), None)


def library_controls(root):
    # Exactly the observed top bar / body / selected bottom Pointers nav /
    # own filter-row structure. A section heading Suggested is not a filter.
    parents = proof.parent_map(root)
    nav = studio_nav(root)
    if nav is None or any(n.get("selected") != ("true" if i == 1 else "false") for i,n in enumerate(nav)):
        return None
    headers = [n for n in exact(root, "text", "Pointers")
               if n.get("clickable") != "true" and nearest_nav_action(n, parents) is None]
    back = action(root, "Back")
    edit = action(root, "Edit new cursor")
    tabs = [filter_action(root, caption) for caption in ("All", "My designs", "Favorites", "Suggested")]
    if back is None or edit is None or any(n is None for n in tabs):
        return None
    if len(set(tabs + [back, edit])) != 6 or not 1 <= len(headers) <= 2:
        return None
    if any(box(n) is None for n in headers + tabs + [back, edit]):
        return None
    bl,bt,br,bb = box(back)
    top = [n for n in headers if bt <= (box(n)[1]+box(n)[3])//2 <= bb
           and (box(n)[2] <= bl or br <= box(n)[0])]
    if (len(top) != 1 or parents.get(top[0]) is not parents.get(back)
            or any(box(n)[1] < bb for n in headers if n is not top[0])):
        return None
    parent = parents.get(tabs[0])
    if (parent is None or parent.get("package") != PACKAGE or box(parent) is None
            or parent.get("clickable") == "true" or parent.get("long-clickable") == "true"
            or any(parents.get(n) is not parent for n in tabs)):
        return None
    pl,pt,pr,pb = box(parent)
    boxes = [box(n) for n in tabs]
    if not (all(pl <= l < r <= pr and pt <= t < b <= pb for l,t,r,b in boxes)
            and max(b[1] for b in boxes) < min(b[3] for b in boxes)
            and all(a[2] <= b[0] or b[2] <= a[0] for i,a in enumerate(boxes) for b in boxes[i+1:])):
        return None
    if (sum(n.get("selected") == "true" for n in tabs) != 1
            or not bb <= box(edit)[1] < min(b[1] for b in boxes)
            or action(root, "Save") is not None or find(root, "Save your design")
            or exact(root, "text", "Make it yours") or find(root, "My profile")):
        return None
    return tabs


def library_context(root):
    tabs = library_controls(root)
    return tabs is not None and tabs[1].get("selected") == "true"


def my_designs_route(root):
    tabs = library_controls(root)
    if tabs is None:
        return None
    target = tabs[1]
    if target.get("selected") == "true":
        return ("already-selected", None)
    if target.get("clickable") == "true" and target.get("selected") == "false":
        return ("select", target)
    return None


def empty_library(root):
    return (library_context(root) and len(exact(root, "text", "Nothing here yet")) == 1
            and len(exact(root, "text", "Save a pointer from Customize or import a design.")) == 1
            and not any(n.get("content-desc", "").startswith("Choose ") for n in native(root)))


def named_card(root):
    if not library_context(root) or exact(root, "text", "Nothing here yet"):
        return None
    # PointerTile source: image button Choose <name>, separately clickable
    # title, overflow Actions for <name>, and named favorite in the tile footer.
    # Demand the unique exact run-title tile, not a draft label; other owner cards may exist.
    choices = [n for n in native(root) if n.get("content-desc", "").startswith("Choose ")]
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
    require(len({choose, name, menu, favorite}) == 4 and choose in choices,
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


def launch():
    adb("shell", "am", "start", "-W", "-n", PACKAGE + "/com.alroy.pointify.MainActivity")
    device.foreground()
    observe(lambda root: True if native(root) else None, "launcher-unconfirmed")



def home_library_expand_action(root):
    """Signed StudioTopBar(Home) and exact same navigation cluster.
    
    Back targets Home(null), not Detail(Library). A long press on Pointers
    calls expand(Library) even if Home is scrolled to the Pointers stage.
    Selected-only semantics are allowed for this LONG gesture, never a tap.
    """
    if any(find(root, caption) for caption in ("Save your design", "My profile", "Sign in", "Publish cursor")):
        return None
    if action(root, "Back") is not None:
        return None
    parents = proof.parent_map(root)
    heads = [n for n in exact(root,"text","Pointify") if n.get("class") == "android.widget.TextView"
             and n.get("clickable") == "false" and parents.get(n) is not None
             and box(parents[n]) == (0,0,1080,176)]
    if len(heads) != 1:
        return None
    nav = studio_nav(root)
    if nav is None:
        return None
    target = nav[1]
    if target.get("long-clickable") != "true" or target.get("enabled") != "true":
        return None
    if (target.get("clickable") != "true" and
            not (target.get("clickable") == "false" and target.get("selected") == "true")):
        return None
    return target


def settle_saved_library_after_back():
    def route(tree):
        direct = my_designs_route(tree)
        if direct is not None:
            return ("expanded",None)
        target = home_library_expand_action(tree)
        return ("expand",target) if target is not None else None
    destination, target = observe(route,"saved-home-or-expanded-library-unconfirmed")
    if destination == "expand":
        need(target is not None,"saved-home-expand-target-unconfirmed")
        touch(target,long=True) # Exactly one guarded expand; no retry or blind tap.
    else:
        need(destination == "expanded" and target is None,"saved-library-route-unconfirmed")
    route, tab = observe(my_designs_route,"saved-library-after-explicit-expand-unconfirmed")
    if route == "select":
        touch(tab)
    else:
        need(route == "already-selected" and tab is None,"saved-library-route-unconfirmed")
    observe(lambda tree: True if library_context(tree) else None,"saved-my-designs-context-unconfirmed")



def one_local_card():
    # Same signed source state machine as the corrected 2428 protected harness.
    settle_saved_library_after_back()
    need(empty_library(body()),'fresh-guest-my-designs-not-empty')
    tap_caption('Edit new cursor')
    observe(lambda t: True if editor_context(t) else None,'editor-unconfirmed')
    tap_caption(SHAPE)
    locate_selected_shape('shape-not-selected')
    set_color('Fill',FILL);set_color('Outline',OUTLINE)
    for row in GEOMETRY:set_geometry(*row)
    verify_recipe()
    tap_caption('Save')
    observe(lambda t:True if find(t,'Save your design') else None,'save-dialog-unconfirmed')
    enter_text(observe(lambda t:field(t) if len(find(t,'Save your design'))==1 else None,'exact-title-field-required'),TITLE)
    hide_editor_ime('save-ime-still-visible')
    def confirm(t):
        e=field(t) if len(find(t,'Save your design'))==1 else None
        return action(t,'Save') if e is not None and TITLE in tags(e) else None
    touch(observe(confirm,'exact-title-save-unavailable')) # one local save only
    observe(lambda t:True if not find(t,'Save your design') else None,'save-not-acknowledged')
    print('offline-native-save-acknowledged=true',flush=True)
    def destination(t):
        if my_designs_route(t) is not None:return ('library',None)
        if shape_editor_viewport(t) is not None:
            back=action(t,'Back')
            if back is not None:return ('back',back)
        return None
    route,n=observe(destination,'saved-route-unconfirmed')
    if route=='back':touch(n)
    else:need(route=='library' and n is None,'unexpected-route')
    settle_saved_library_after_back()

def diagnostic_reopen(phase):
    # Read-only exact candidate masked predicates; bounded ordinal and direction.
    # Existing strict selector and proposed three-control witness run on one same
    # native tree; no raw values, screenshots, record counts, names, XML or IDs.
    missed=0
    for ordinal,move in enumerate((None,)+('down',)*7+('up',)*12+('down',)*7):
        if move:scroll(move)
        tree=body()
        if not library_context(tree):
            print('offline-card-observation='+json.dumps({'phase':phase,'ordinal':ordinal,'move':move or 'initial','library_context':False}),flush=True)
            continue
        try:old=named_card(tree);old_status='PASS' if old is not None else 'FAIL'
        except Stop:old=None;old_status='FAIL'
        report=classify(tree,TITLE,library_context=True,original_card_predicate=old_status)
        print('offline-card-observation='+json.dumps({'phase':phase,'ordinal':ordinal,'move':move or 'initial',**asdict(report)},sort_keys=True,separators=(',',':')),flush=True)
        new=exact_candidate_card(sys.modules[__name__],tree)
        if new is None:
            missed+=1;continue
        if old is not None:need(old is new,'selector-disagreement-target')
        touch(new)
        observe(lambda t:True if editor_context(t) else None,'saved-editor-not-open')
        verify_recipe()
        print('offline-native-card-reopen='+phase+';old='+old_status+';new=PASS;recipe=exact',flush=True)
        return
    raise Stop('offline-local-target-not-observed-bounded;no-absence-inference')

def run(apk,signer):
    global device
    e=os.environ
    need(e.get('GITHUB_ACTIONS')=='true' and e.get('RUNNER_ENVIRONMENT')=='github-hosted' and
        e.get('GITHUB_REPOSITORY')=='alroy214/Pointify' and e.get('GITHUB_REPOSITORY_ID')=='1485379041' and
        e.get('GITHUB_ACTOR_ID')=='31711733' and e.get('GITHUB_REF')=='refs/heads/review/native-2428-offline-card-witness-v2' and
        e.get('GITHUB_EVENT_NAME')=='push' and e.get('GITHUB_RUN_ATTEMPT')=='1' and
        e.get('GITHUB_SHA')==e.get('GITHUB_WORKFLOW_SHA') and re.fullmatch('[a-f0-9]{40}',e.get('GITHUB_SHA','')) and
        e.get('GITHUB_WORKFLOW_REF')=='alroy214/Pointify/.github/workflows/review-native-2428-offline-card-witness.yml@refs/heads/review/native-2428-offline-card-witness-v2' and
        re.fullmatch('[1-9][0-9]{0,18}',e.get('GITHUB_RUN_ID','')),'exact-offline-hosted-run-required')
    need(not any(k in e for k in ('ACTIONS_ID_TOKEN_REQUEST_URL','POINTIFY_PIXEL_OTTER_EMAIL','POINTIFY_PIXEL_OTTER_PASSWORD')),'unexpected-protected-context')
    need(apk.is_file() and apk.stat().st_size==APK_BYTES and hashlib.sha256(apk.read_bytes()).hexdigest()==APK_SHA,'apk-digest-size')
    certs,_=proof.command((signer,'verify','--verbose','--print-certs',str(apk)),timeout=60)
    proof.verify_signer_output(certs)
    device=OfflineDevice()
    need(proof.package_absent(device.adb('shell','pm','list','packages','--user','0')),'fresh-package-required')
    device.adb('shell','wm','size','1080x1920');device.adb('shell','wm','density','320')
    device.adb('shell','settings','put','secure','show_ime_with_hard_keyboard','0')
    proof.prepare_offline() # Fail closed. No online fallback.
    proof.offline()
    device.adb('install',str(apk),timeout=90)
    state=device.adb('shell','dumpsys','package',PACKAGE)
    need(re.search(r'(?m)^\s*versionCode=102428(?:\s|$)',state) and re.search(r'(?m)^\s*versionName=0\.2\.58-preview-2428\s*$',state),'installed-version')
    installed=device.adb('shell','pm','path',PACKAGE).strip()
    need(re.fullmatch(r'package:/data/app/[^\r\n]+/base\.apk',installed),'installed-path')
    need(device.adb('shell','sha256sum',installed.removeprefix('package:')).split()[0]==APK_SHA,'installed-digest')
    print('offline-signed2428-install-exact=true',flush=True)
    launch();one_local_card();diagnostic_reopen('same-session')
    proof.offline();device.adb('shell','am','force-stop',PACKAGE)
    launch()
    # Relaunch may retain the exact clean editor; one guarded Back returns
    # Home. Otherwise wait for the verified Home/expanded library only.
    def relaunch_route(t):
        if my_designs_route(t) is not None or home_library_expand_action(t) is not None:return ('library-or-home',None)
        if shape_editor_viewport(t) is not None:
            back=action(t,'Back')
            if back is not None:return ('back',back)
        return None
    route,back=observe(relaunch_route,'post-force-stop-route-unconfirmed')
    if route=='back':touch(back)
    else:need(route=='library-or-home' and back is None,'post-force-stop-route-unconfirmed')
    settle_saved_library_after_back()
    diagnostic_reopen('post-force-stop')
    proof.offline();print('offline-native-guest-diagnostic-complete;no-provider-no-share',flush=True)

if __name__=='__main__':
    try:
        if len(sys.argv)!=4 or sys.argv[1]!='--run-offline':raise Stop('explicit-offline-only-required')
        run(Path(sys.argv[2]),sys.argv[3])
    except Stop as e:
        print('offline-native-stop='+str(e),file=sys.stderr);sys.exit(1)
    except Exception:
        print('offline-native-stop=bounded-unclassified-error',file=sys.stderr);sys.exit(1)
