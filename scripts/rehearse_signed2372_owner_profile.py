"""Stage 2 owner identity witness only, using signed official Preview 2372.
No Share, Publish, Retry, writes via API, root, instrumentation, token export or media artifact.
Ordinary app sign-in can trigger its own named-bank sync. An independent current owner-bank and
hidden-slot read witness, exact one-shot environment review, and prior Stage 1 PASS must precede it.
The Stage 1 offline fixture may never be published or imported into the account. This disposable
identity run is separate; the later one-Share run must re-prove candidate identity/local state.
"""
import os
import re
import shlex
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
# Only the reviewed signed artifact verifier and pure UI/foreground predicates. Never invoke its
# offline exercise or import the old historical publication/inventory helper.
import rehearse_signed2372_local_only as proof

PACKAGE = proof.PACKAGE
BRANCH = 'refs/heads/review/qa-2372-native-owner-preflight'
WORKFLOW = 'alroy214/Pointify/.github/workflows/rehearse-signed2372-owner-preflight.yml@' + BRANCH
EXPECTED_HANDLE = '@pixel_otter_0260'
DUMP = '/sdcard/pointify-owner-preflight-transient.xml'


def need(ok, reason):
    if not ok:
        raise proof.Stop(reason)


def workflow_gate():
    env = os.environ
    sha = env.get('GITHUB_SHA', '')
    exact = {'GITHUB_ACTIONS': 'true', 'RUNNER_ENVIRONMENT': 'github-hosted',
             'GITHUB_REPOSITORY': 'alroy214/Pointify', 'GITHUB_REPOSITORY_ID': '1485379041',
             'GITHUB_ACTOR_ID': '31711733', 'GITHUB_RUN_ATTEMPT': '1', 'GITHUB_EVENT_NAME': 'push',
             'GITHUB_REF': BRANCH, 'GITHUB_WORKFLOW_REF': WORKFLOW,
             'GITHUB_WORKFLOW_SHA': sha, 'QA_OWNER_REVIEW_SHA': sha,
             'QA_OWNER_SESSION_EFFECTS_APPROVED': 'true'}
    need(re.fullmatch('[a-f0-9]{40}', sha) and all(env.get(k) == v for k,v in exact.items()), 'exact-owner-review-required')
    # These are independent reviewer attestations, not assertions that this script performed the
    # underlying owner read or Stage1 run. Their exact evidence must be verified before pinning.
    for key in ('QA_STAGE1_LOCAL_RECEIPT_SHA256', 'QA_CURRENT_OWNER_BANK_AND_HIDDEN_INVENTORY_RECEIPT_SHA256'):
        need(re.fullmatch('[a-f0-9]{64}', env.get(key, '')), 'independent-preflight-receipts-required')


def shell(args, *, data=None, timeout=30):
    r = subprocess.run(args, input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    need(r.returncode == 0, 'bounded-device-command-failed')
    return r.stdout.decode('utf-8', 'strict')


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
            self.adb('shell','rm','-f',DUMP)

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
    del email,password,value,fields
    _,node = device.observe(lambda t: proof.action(t,'Sign in') if login_fields(t) is not None else None,'exact-submit-required')
    device.tap(node) # Exactly one native sign-in submission; never retry.
    device.observe(owner_profile,'exact-native-owner-unconfirmed',seconds=90)
    print('stage2-native-owner-profile=verified; exact current-account header, handle, edit-control; NO Share or Publish',flush=True)


def run(apk, signer):
    workflow_gate()
    # Pop secrets before ALL subprocesses, pass only into authenticate through local memory below.
    access = {k:os.environ.pop(k,'') for k in ('POINTIFY_PIXEL_OTTER_EMAIL','POINTIFY_PIXEL_OTTER_PASSWORD')}
    proof.verify_apk(apk,signer)
    device=Device()
    need(proof.package_absent(device.adb('shell','pm','list','packages','--user','0')),'fresh-install-required')
    device.adb('shell','wm','size','1080x1920'); device.adb('shell','wm','density','320')
    device.adb('shell','settings','put','secure','show_ime_with_hard_keyboard','0')
    device.adb('install',str(apk),timeout=90)
    state=device.adb('shell','dumpsys','package',PACKAGE)
    need(re.search(r'(?m)^\s*versionCode=102372(?:\s|$)',state) and re.search(r'(?m)^\s*versionName=0\.2\.58-preview-2372\s*$',state),'installed-version')
    installed=device.adb('shell','pm','path',PACKAGE).strip()
    need(re.fullmatch(r'package:/data/app/[^\r\n]+/base\.apk',installed),'installed-apk-path')
    need(device.adb('shell','sha256sum',installed.removeprefix('package:')).split()[0]==proof.APK_SHA,'installed-apk-digest')
    try:
        os.environ.update(access); access.clear()
        authenticate(device)
    finally:
        for k in ('POINTIFY_PIXEL_OTTER_EMAIL','POINTIFY_PIXEL_OTTER_PASSWORD'): os.environ.pop(k,None)
        device.adb('shell','rm','-f',DUMP)
        device.adb('shell','am','force-stop',PACKAGE)
        # End disposable session; no explicit app logout operation, no screenshots or artifacts.
    print('stage2-stop-before-share; hidden owner-slot proof and prior local persistence evidence remain separate reviewer receipts',flush=True)


if __name__=='__main__':
    try:
        if len(sys.argv)!=4 or sys.argv[1]!='--run-protected': raise proof.Stop('explicit-protected-stage-required')
        run(Path(sys.argv[2]),sys.argv[3])
    except proof.Stop as exc:
        # Fixed gate strings only; never raw XML, HTTP errors, credential material or exceptions.
        print('stage2-stop='+str(exc),file=sys.stderr); sys.exit(1)
    except Exception:
        print('stage2-stop=bounded-unclassified-error',file=sys.stderr); sys.exit(1)
