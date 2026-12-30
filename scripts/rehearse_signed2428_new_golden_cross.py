"""One actual signed2428 distinct Golden Cross: approved same-run exact owner read -> one login -> native save/reopen -> one Publish -> autonomous public readback. Historical Run16 source control sequence plus current signed2372 visible controls. No offline prerequisite, instrumented APK, root, account creation, manual remote mutation or retry. New operation receipt must be independently verified after actual Share.
"""
import os, json, struct, urllib.request, urllib.parse, urllib.error, hashlib
import re
import shlex
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
# Only the reviewed signed artifact verifier and pure UI/foreground predicates. Never invoke its
# offline exercise or import the old historical publication/inventory helper.
sys.path.insert(0,str(Path.cwd()/'reviewed-qa'/'scripts'))
import rehearse_signed2372_local_only as proof

PACKAGE = proof.PACKAGE
APK_SHA = '9d78bde4f37b4d1a2c832ffe7c080c9e53b6faf83f416fdcdc6338c5c0809c69'
APK_BYTES = 6441713
BRANCH = 'refs/heads/review/native-owner-allocation-preflight'
WORKFLOW = 'alroy214/Pointify/.github/workflows/review-native-owner-allocation-preflight.yml@' + BRANCH
EXPECTED_HANDLE = '@pixel_otter_0260'
DUMP = '/data/local/tmp/pointify-native-golden-cross-2428-ui.xml'
CANDIDATE='1eacfcd9eca881315528a24e3e081a5d81ab05e33572d1972ea9f5abf64e4a7a'
SHAPE,FILL,OUTLINE='Cross','F6B14D','2D1A42'
GEOMETRY=proof.GEOMETRY
TITLE='QA 2428 Golden Cross '+os.environ.get('GITHUB_RUN_ID','')
RECIPE=(SHAPE,FILL,OUTLINE,38,3.0,50,50)


def need(ok, reason):
    if not ok:
        raise proof.Stop(reason)


def workflow_gate():
    env=os.environ; sha=env.get('GITHUB_SHA',''); run_id=env.get('GITHUB_RUN_ID','')
    needed={'GITHUB_ACTIONS':'true','RUNNER_ENVIRONMENT':'github-hosted','GITHUB_REPOSITORY':'alroy214/Pointify',
            'GITHUB_REPOSITORY_ID':'1485379041','GITHUB_ACTOR_ID':'31711733','GITHUB_RUN_ATTEMPT':'1','GITHUB_EVENT_NAME':'push',
            'GITHUB_REF':BRANCH,'GITHUB_WORKFLOW_REF':WORKFLOW,'GITHUB_WORKFLOW_SHA':sha,'QA_NATIVE_REVIEW_SHA':sha,
            'QA_OWNER_CANDIDATE_SHA256':CANDIDATE,'QA_OWNER_READ_RUN_ID':run_id,'QA_OWNER_READ_READY':'true'}
    need(re.fullmatch('[a-f0-9]{40}',sha) and re.fullmatch('[1-9][0-9]{0,18}',run_id) and all(env.get(k)==v for k,v in needed.items()),'exact-same-run-native-review-required')
    need(re.fullmatch('[a-f0-9]{64}',env.get('QA_OWNER_WITNESS_SHA256','')),'owner-read-witness-required')


# Finite, non-sensitive diagnostic labels only. Never log command arguments,
# device output, UI XML, exception detail or protected input.
COMMAND_LABELS = {
    ('devices',): 'device-list', ('shell','getprop'): 'device-prop',
    ('shell','am','get-current-user'): 'device-user', ('forward','--list'): 'forward-list',
    ('reverse','--list'): 'reverse-list', ('shell','dumpsys','activity'): 'foreground',
    ('shell','uiautomator','dump'): 'ui-dump', ('shell','cat'): 'ui-read',
    ('shell','rm'): 'ui-cleanup', ('shell','input','tap'): 'native-tap',
    ('shell','-T','sh','-s'): 'protected-input', ('shell','input','keyevent'): 'native-key',
    ('shell','input','swipe'): 'native-gesture', ('shell','dumpsys','input_method'): 'ime-read',
    ('shell','am','start'): 'activity-start', ('shell','am','force-stop'): 'activity-stop',
    ('shell','pm','list'): 'package-list', ('shell','wm','size'): 'screen-size',
    ('shell','wm','density'): 'screen-density', ('shell','settings','put','secure'): 'ime-config',
    ('shell','settings','put','system'): 'screen-timeout', ('install',): 'apk-install',
    ('shell','dumpsys','package'): 'package-info', ('shell','pm','path'): 'apk-path',
    ('shell','sha256sum'): 'installed-digest',
}


def command_category(args):
    command = tuple(args[3:] if args[:2] == ['adb','-s'] else args[1:])
    return next((label for prefix,label in COMMAND_LABELS.items() if command[:len(prefix)] == prefix), 'other-adb')


def shell(args, *, data=None, timeout=30):
    label = command_category(args)
    try:
        r = subprocess.run(args, input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    except subprocess.TimeoutExpired:
        raise proof.Stop('device-command-'+label+'-timeout') from None
    except OSError:
        raise proof.Stop('device-command-'+label+'-launch-error') from None
    need(r.returncode == 0, 'device-command-'+label+'-nonzero')
    try:
        return r.stdout.decode('utf-8', 'strict')
    except UnicodeDecodeError:
        raise proof.Stop('device-command-'+label+'-decode-error') from None


def cleanup(fn):
    primary = sys.exc_info()[0] is not None
    try:
        fn()
    except proof.Stop:
        if not primary: raise
        print('native-golden-cross-2428-cleanup=failed-after-primary',flush=True)


class Device:
    def __init__(self):
        listing = shell(['adb', 'devices']).splitlines()[1:]
        rows = [x.split() for x in listing if x.strip()]
        need(len(rows) == 1 and len(rows[0]) == 2 and rows[0][1] == 'device' and re.fullmatch(r'emulator-[0-9]+', rows[0][0]), 'single-emulator-required')
        self.serial = rows[0][0]
        need(self.adb('shell','getprop','ro.kernel.qemu').strip() == '1', 'not-emulator')
        need(self.adb('shell','am','get-current-user').strip() == '0', 'current-user-not-zero')
        need(not self.adb('forward','--list').strip() and not self.adb('reverse','--list').strip(), 'unexpected-forwarding')

    def adb(self, *args, data=None, timeout=30):
        return shell(['adb', '-s', self.serial, *args], data=data, timeout=timeout)

    def foreground(self):
        need(proof.resumed_pointify(self.adb('shell','dumpsys','activity','activities')), 'native-foreground-unconfirmed')

    def body(self):
        self.foreground()
        try:
            self.adb('shell','uiautomator','dump','--compressed',DUMP)
            raw = self.adb('shell','cat',DUMP)
            need(len(raw) <= 512000, 'ui-tree-bound')
            root = ET.fromstring(raw)
            need(proof.native(root), 'native-screen-required')
            self.foreground()
            return root
        finally:
            cleanup(lambda: self.adb('shell','rm','-f',DUMP))

    def tap(self, node):
        self.foreground()
        x,y = center(node)
        self.adb('shell','input','tap',str(x),str(y))

    def secret_field(self, node, value):
        self.foreground()
        x,y = center(node)
        # Secret stays in process memory and stdin, never an argv, file, XML artifact or error.
        self.adb('shell','-T','sh','-s',data=('input tap %d %d\ninput text %s\n' % (x,y,shlex.quote(value))).encode('ascii'))
        if ime_shown(self):
            self.foreground()
            self.adb('shell','input','keyevent','KEYCODE_BACK')
            time.sleep(.6)
        need(not ime_shown(self), 'ime-still-visible')

    def observe(self, pred, reason, seconds=60):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            tree = self.body()
            result = pred(tree)
            if result is not None:
                return tree, result
            time.sleep(.8)
        raise proof.Stop(reason)


def ime_shown(device):
    raw = device.adb('shell','dumpsys','input_method')
    m = re.search(r'\bmInputShown=(true|false)\b',raw)
    need(m is not None, 'ime-state-unconfirmed')
    return m.group(1) == 'true'


def center(n):
    b = proof.box(n)
    need(b is not None, 'native-control-bounds')
    l,t,r,d = b
    return (l+r)//2, (t+d)//2


def inside(child, parent):
    a,b = proof.box(child),proof.box(parent)
    return bool(a and b and b[0]<=a[0]<a[2]<=b[2] and b[1]<=a[1]<a[3]<=b[3])


def field_label(tree, field, label):
    matches = proof.find(tree,label)
    if len(matches) != 1: return False
    node = matches[0]
    if node is field or any(n is node for n in field.iter()) or inside(node,field): return True
    parents = proof.parent_map(tree); parent = parents.get(field)
    for _ in range(2):
        if parent is None or parent.get('package') != PACKAGE: break
        contained = [n for n in parent.iter('node') if n.get('package') == PACKAGE and n.get('class') == 'android.widget.EditText']
        if contained == [field] and any(n is node for n in parent.iter()):
            return inside(node,parent) and inside(field,parent)
        parent = parents.get(parent)
    return False


def login_fields(tree):
    fields = [n for n in proof.native(tree) if n.get('class') == 'android.widget.EditText']
    if len(fields) != 2 or any(n.get('enabled') != 'true' for n in fields): return None
    notice = proof.find(tree,'Sign in to share designs, star and react, or edit your profile.')
    parents = proof.parent_map(tree)
    def static(n):
        if n.get('class') != 'android.widget.TextView' or n.get('clickable') == 'true': return False
        parent = parents.get(n)
        for _ in range(3):
            if parent is None: break
            if parent.get('clickable') == 'true' and inside(n,parent): return False
            parent = parents.get(parent)
        return True
    headers = [n for n in proof.find(tree,'Sign in') if static(n)]
    email = [n for n in fields if field_label(tree,n,'Email')]
    password = [n for n in fields if field_label(tree,n,'Password')]
    if len(headers)!=1 or len(notice)!=1 or len(email)!=1 or len(password)!=1 or email[0] is password[0]: return None
    if email[0].get('password') == 'true' or password[0].get('password') != 'true': return None
    if not center(headers[0])[1] < center(notice[0])[1] < center(email[0])[1] < center(password[0])[1]: return None
    return email[0],password[0]


def login_route(tree):
    if login_fields(tree) is not None: return ('form',None)
    if any(n.get('class') == 'android.widget.EditText' for n in proof.native(tree)): return None
    for label in ('Sign in','My profile','You'):
        node = proof.action(tree,label)
        if node is not None: return label,node
    return None


def owner_profile(tree):
    handles = {tag for n in proof.native(tree) for tag in proof.tags(n) if re.fullmatch(r'@[a-z_]+_[0-9]{4}',tag)}
    heads = proof.find(tree,'My profile'); owners = proof.find(tree,EXPECTED_HANDLE)
    edit = proof.action(tree,'Edit profile')
    if handles != {EXPECTED_HANDLE} or len(heads)!=1 or len(owners)!=1 or edit is None: return None
    _,top = center(heads[0]); x,y = center(owners[0]); ex,ey = center(edit)
    return True if top < y < ey and ey-y<=300 and abs(x-ex)<=220 else None


def authenticate(device):
    # Remove material from inherited environment before any child process obtains it.
    email = os.environ.pop('POINTIFY_PIXEL_OTTER_EMAIL','')
    password = os.environ.pop('POINTIFY_PIXEL_OTTER_PASSWORD','')
    need(re.fullmatch(r'[A-Za-z0-9_.+@-]{4,128}',email) and email.count('@')==1 and re.fullmatch(r'[!-~]{8,128}',password) and '%' not in password,'protected-account-material-unavailable')
    device.adb('shell','am','start','-W','-n',PACKAGE+'/com.alroy.pointify.MainActivity')
    _,(route,node) = device.observe(login_route,'account-initial-route')
    print('native-account-initial-route=verified',flush=True)
    if route=='You':
        device.tap(node)
        _,(route,node) = device.observe(lambda t: (r if (r:=login_route(t)) and r[0]!='You' else None),'account-tab-route')
    if route=='My profile':
        device.tap(node)
        _,(route,node) = device.observe(lambda t: (r if (r:=login_route(t)) and r[0] in ('Sign in','form') else None),'account-profile-route')
    if route=='Sign in': device.tap(node)
    for index,value in enumerate((email,password)):
        _,fields = device.observe(login_fields,'exact-login-form-required')
        device.secret_field(fields[index],value)
        print('native-login-field-'+str(index+1)+'=entered',flush=True)
    del email,password,value,fields
    _,node = device.observe(lambda t: proof.action(t,'Sign in') if login_fields(t) is not None else None,'exact-submit-required')
    device.tap(node) # Exactly one native sign-in submission; never retry.
    print('native-login-submit=one-attempt',flush=True)
    device.observe(owner_profile,'exact-native-owner-unconfirmed',seconds=90)
    print('native-owner-profile=verified; exact current-account header, handle, edit-control',flush=True)



# The approved signed verifier and pure predicates are imported from exact pinned Stage1 source.
# NO offline adb/body/launch wrapper or historical publisher is imported or invoked.
require=need
Stop=proof.Stop
Incomplete=proof.Stop
native,find,action,box,tags=proof.native,proof.find,proof.action,proof.box,proof.tags
device=None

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



PUBLIC_READ_STAGES = frozenset(("main-ref","creator-readme","regular-profile","matching-page","matching-png"))


def public_read_diagnostic(stage, outcome, status=None):
    # Static stage and finite outcome; no URLs, asset IDs, headers, response
    # bodies, exception text, credential values or private account input.
    need(stage in PUBLIC_READ_STAGES and outcome in ("http-error","transport-error","timeout","response-framing","response-bound"),"public-read-diagnostic-invalid")
    if status is not None:
        need(type(status) is int and 100 <= status <= 599,"public-read-status-invalid")
    print("public-gallery-read-stage="+stage+" outcome="+outcome+
          (" http-status="+str(status) if status is not None else ""),flush=True)


def github_bytes(url, maximum, *, stage, asset=False, missing_ok=False):
    need(stage in PUBLIC_READ_STAGES,"public-read-stage-invalid")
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
                public_read_diagnostic(stage,"response-framing")
                raise Incomplete("GitHub public gallery returned unexpected response framing.")
            body = reply.read(maximum + 1)
            if not 0 < len(body) <= maximum:
                public_read_diagnostic(stage,"response-bound")
                raise Incomplete("GitHub public gallery response exceeded the fixed verification bound.")
            return body
    except urllib.error.HTTPError as error:
        if missing_ok and error.code == 404:
            return None
        status=error.code if type(error.code) is int and 100 <= error.code <= 599 else None
        public_read_diagnostic(stage,"http-error",status)
        raise Incomplete("GitHub public gallery read failed; no next publication attempted.") from None
    except (TimeoutError,urllib.error.URLError,OSError) as error:
        reason=getattr(error,"reason",None) if isinstance(error,urllib.error.URLError) else None
        public_read_diagnostic(stage,"timeout" if isinstance(error,TimeoutError) or isinstance(reason,TimeoutError) else "transport-error")
        raise Incomplete("GitHub public gallery transport failed; no next publication attempted.") from None


def inspect_public():
    import json, re, struct
    shape, fill, outline, size, stroke, x, y = RECIPE
    def f32(value):
        return struct.unpack('!f', struct.pack('!f', value))[0]
    colors = [int('ff' + value, 16) - (1 << 32) for value in (fill, outline)]
    ref = json.loads(github_bytes('https://api.github.com/repos/alroy214/Pointify/git/ref/heads/main',8192,stage='main-ref'))
    commit = ref['object']['sha']
    if ref.get('ref') != 'refs/heads/main' or not re.fullmatch('[0-9a-f]{40}',commit):
        raise ValueError('public inventory revision invalid')
    docs = 'https://raw.githubusercontent.com/alroy214/Pointify/'+commit+'/docs/community-cursor-library/'
    creator = github_bytes(docs+'creators/pixel_otter_0260/README.md',65536,stage='creator-readme').decode()
    if not creator.startswith('# pixel_otter_0260\n'):
        raise ValueError('public creator identity invalid')
    regular = re.search(r'(?ms)^## Regular\s*\n(.*?)(?=^## |\Z)',creator)
    if regular is None: raise ValueError('public Regular inventory absent')
    stems = set(re.findall(r'\.\./\.\./cursors/(cursor-[0-9a-f]{64})\.md',regular[1]))
    if len(stems)>25: raise ValueError('public inventory bound exceeded')
    releases = 'https://github.com/alroy214/Pointify/releases/download/community-cursor-library/'
    matched=[]
    for stem in sorted(stems):
        profile=json.loads(github_bytes(releases+stem+'.pointify',200000,stage='regular-profile',asset=True))
        values=[profile.get(k) for k in ('size','stroke','opacity','x','y')]
        need(type(profile) is dict and profile.get('format')=='pointify-profile' and profile.get('version')==1 and
                profile.get('image') is None and all(type(profile.get(k)) is int for k in ('fill','outline')) and
                type(profile.get('shape')) is str and all(type(v) in (int,float) and abs(v)<=100 for v in values),'public-profile-unreadable')
        if not (profile.get('format')=='pointify-profile' and profile.get('version')==1 and
                profile.get('shape')==shape and [profile.get('fill'),profile.get('outline')]==colors and
                'image' in profile and profile['image'] is None and
                all(type(v) in (int,float) and abs(v)<=100 for v in values) and
                list(map(f32,values))==list(map(f32,(size,stroke,1,x/100,y/100)))): continue
        page=github_bytes(docs+'cursors/'+stem+'.md',12000,stage='matching-page').decode()
        if not (page.startswith('# ') and 'Type: Regular\n' in page and
                '[`pixel_otter_0260`](../creators/pixel_otter_0260/)' in page and
                releases+stem+'.pointify' in page and releases+stem+'.png' in page):
            raise ValueError('exact public artwork missing creator page or links')
        image=github_bytes(releases+stem+'.png',512000,stage='matching-png',asset=True)
        if not image.startswith(b'\x89PNG\r\n\x1a\n'): raise ValueError('exact public PNG invalid')
        matched.append(stem)
    if len(matched)>1: raise ValueError('duplicate exact public vector')
    return commit, stems, matched



def leave_profile_and_open_library():
    # Account is an overlay on the signed Studio Scaffold. Its non-account
    # long-press navigation explicitly closes that overlay and expands Library.
    # Keep the independently verified owner in the very same fresh UI tree as
    # the unique, geometric studio tab cluster. Never blindly press Back.
    node = observe(lambda tree: library_nav(tree) if owner_profile(tree) is not None else None,
                   "verified-owner-studio-nav-unavailable")
    touch(node, long=True)
    route, tab = observe(lambda tree: my_designs_route(tree) if owner_profile(tree) is None else None,
                         "library-unconfirmed")
    if route == "select":
        touch(tab)
    else:
        need(route == "already-selected" and tab is None, "library-route-unconfirmed")
    observe(lambda tree: True if library_context(tree) else None, "my-designs-context-unconfirmed")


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


def create_save_reopen():
    leave_profile_and_open_library()
    # Run-specific title; fresh emulator and attempt=1. Account may already contain unrelated cards.
    need(not find(body(),TITLE),'unexpected-existing-run-title')
    tap_caption('Edit new cursor')
    observe(lambda t: True if editor_context(t) else None,'new-editor-context-unconfirmed')
    tap_caption(SHAPE)
    locate_selected_shape("shape-not-selected-after-tap")
    print("native-golden-cross-2428-selection=checked-native-shape-control",flush=True)
    set_color('Fill',FILL); set_color('Outline',OUTLINE)
    for row in GEOMETRY: set_geometry(*row)
    verify_recipe()
    tap_caption('Save')
    observe(lambda t: True if find(t,'Save your design') else None,'save-dialog-unconfirmed')
    enter_text(observe(lambda t: field(t) if len(find(t,'Save your design')) == 1 else None,
                       'run-title-field-required'),TITLE)
    hide_editor_ime('save-ime-still-visible')
    def confirm_save(tree):
        edit = field(tree) if len(find(tree,'Save your design')) == 1 else None
        return action(tree,'Save') if edit is not None and TITLE in tags(edit) else None
    touch(observe(confirm_save,'save-exact-title-dialog-unavailable'))
    observe(lambda t: True if not find(t,'Save your design') else None,'save-not-confirmed')
    # One in-process return only. Force-stop persistence is a separate regression
    # and cannot block this fresh publication or authorize a second Save.
    print('native-golden-cross-2428-save-dialog-dismissed=exact-title-confirmed',flush=True)
    def after_save(tree):
        if my_designs_route(tree) is not None:
            return ('library',None)
        # The real signed2372 top bar, selected Customize tab and scroll
        # viewport uniquely bind the actual Back control to the editor.
        if shape_editor_viewport(tree) is not None:
            back = action(tree,'Back')
            if back is not None:
                return ('back',back)
        return None
    destination, back = observe(after_save,'saved-editor-or-library-route-unconfirmed')
    if destination == 'back':
        touch(back)
    else:
        need(destination == 'library' and back is None,'saved-route-unconfirmed')
    settle_saved_library_after_back()
    row=locate(named_card,'unique-persisted-run-card-absent'); touch(row)
    observe(lambda t: True if editor_context(t) else None,'saved-editor-not-open')
    verify_recipe()
    print('native-golden-cross-2428-save-reopen=exact; candidate-sha256='+CANDIDATE,flush=True)


def publish_once():
    # No submission if UI exposes any uncertain/existing status or duplicate action.
    tap_caption('Share')
    menu=observe(lambda t: t if find(t,'Publish cursor') or find(t,'Hide') or find(t,'Hide cursor') else None,'share-menu-unconfirmed')
    forbidden=('Published','Hidden','Publishing','Uploading cursor to Community...','Uploading cursor to Community…','Checking…','Checking status','Status unknown','Refresh status','Publication status not verified','Could not verify. Tap to try again.','Update cursor','Restore cursor','Hide','Hide cursor','Hide from Community','Cancel upload')
    need(not any(find(menu,label) for label in forbidden) and len(find(menu,'Publish cursor'))==1,'native-publication-eligibility-unconfirmed')
    node=action(menu,'Publish cursor'); need(node is not None,'single-native-publish-action-required')
    print('native-golden-cross-2428-publish-tap=one-attempt; no additional native mutation',flush=True)
    touch(node) # Exactly one real action. Never tap Share/Publish/Retry again, even if ambiguous.


def run(apk,signer):
    global device
    workflow_gate()
    # Public creator-specific proof, not a new full Render catalog run. Secrets never reach public reads/tools.
    access={k:os.environ.pop(k,'') for k in ('POINTIFY_PIXEL_OTTER_EMAIL','POINTIFY_PIXEL_OTTER_PASSWORD')}
    _,baseline,matched=inspect_public(); need(not matched,'planned-recipe-already-public')
    print('creator-public-baseline=planned-golden-cross-2428-absent',flush=True)
    # Use the immutable existing helper only for the independently pinned signer
    # parser, not the retired 2372 artifact constants.
    need(apk.is_file() and apk.stat().st_size == APK_BYTES, "apk-size")
    need(hashlib.sha256(apk.read_bytes()).hexdigest() == APK_SHA, "apk-digest")
    certs, _ = proof.command((signer, "verify", "--verbose", "--print-certs", str(apk)), timeout=60)
    proof.verify_signer_output(certs)
    print("signed2428-apk=exact-digest-single-pinned-cert",flush=True)
    device=Device()
    print('native-device-guards=verified',flush=True)
    need(proof.package_absent(device.adb('shell','pm','list','packages','--user','0')),'fresh-official-install-required')
    device.adb('shell','wm','size','1080x1920'); device.adb('shell','wm','density','320')
    device.adb('shell','settings','put','secure','show_ime_with_hard_keyboard','0')
    device.adb('shell','settings','put','system','screen_off_timeout','1200000')
    device.adb('install',str(apk),timeout=90)
    state=device.adb('shell','dumpsys','package',PACKAGE)
    need(re.search(r'(?m)^\s*versionCode=102428(?:\s|$)',state) and re.search(r'(?m)^\s*versionName=0\.2\.58-preview-2428\s*$',state),'installed-version')
    installed=device.adb('shell','pm','path',PACKAGE).strip()
    need(re.fullmatch(r'package:/data/app/[^\r\n]+/base\.apk',installed),'installed-apk-path')
    need(device.adb('shell','sha256sum',installed.removeprefix('package:')).split()[0]==APK_SHA,'installed-apk-digest')
    print('native-installed-apk=exact-version-and-digest',flush=True)
    try:
        os.environ.update(access); access.clear()
        authenticate(device) # one current exact owner login; existing bank verified before login by same run
        create_save_reopen()
        publish_once()
        # Let normal autonomous server/GitHub flow finish; no app navigation, Retry, refresh or manual dispatch.
        time.sleep(300)
        device.foreground()
        commit,stems,matched=inspect_public()
        need(baseline.issubset(stems),'previous-creator-gallery-changed')
        if not matched:
            raise Stop('public-result-pending-after-single-native-tap')
        need(len(matched)==1 and matched[0] not in baseline and stems-baseline=={matched[0]},'new-public-gallery-not-exact')
        print('native-golden-cross-2428-public-exact='+commit+'/'+matched[0],flush=True)
        print('authoritative-current-head-operation-verification-required-separately; no duplicate or replay',flush=True)
    finally:
        for k in ('POINTIFY_PIXEL_OTTER_EMAIL','POINTIFY_PIXEL_OTTER_PASSWORD'): os.environ.pop(k,None)
        if device is not None: cleanup(lambda: device.adb('shell','rm','-f',DUMP))
        # No force-stop after actual Share; the disposable runner owns eventual session cleanup.


if __name__=='__main__':
    try:
        if len(sys.argv)!=4 or sys.argv[1]!='--run-protected': raise Stop('explicit-protected-one-run-required')
        run(Path(sys.argv[2]),sys.argv[3])
    except Stop as exc:
        print('native-golden-cross-2428-stop='+str(exc),file=sys.stderr); sys.exit(1)
    except Exception:
        print('native-golden-cross-2428-stop=bounded-unclassified-error; no retry',file=sys.stderr); sys.exit(1)
