import json, re, subprocess, sys, time, xml.etree.ElementTree as ET
from pathlib import Path
sys.path.insert(0,str(Path.cwd()/'reviewed-qa'/'scripts'))
import rehearse_signed2372_local_only as p
P=p.PACKAGE
LABELS=('Home','Pointers','Customize','Settings','Back','Edit new cursor','All','My designs','Favorites','Suggested','Nothing here yet','Make it personal','Make it yours','Save','My profile','Save your design','Shape','Shapes','Cross','Arrow','Circle','Square','Triangle','Diamond','Heart','Star','Fill','Outline','Outline width','Size','Transparency','Horizontal','Vertical','Share','Publish cursor')
CLASSES={'android.widget.TextView':'text','android.widget.Button':'button','android.widget.FrameLayout':'frame','android.view.View':'view','android.view.ViewGroup':'group','android.widget.TabWidget':'tab','android.widget.HorizontalScrollView':'hscroll','android.widget.ScrollView':'vscroll'}
DUMP='/data/local/tmp/pointify-library-witness.xml'
def require(ok, reason):
    if not ok: raise p.Stop(reason)
def command(args, phase, timeout=30):
    try: r=subprocess.run(args,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=timeout)
    except (OSError,subprocess.TimeoutExpired): raise p.Stop(phase+'-unavailable') from None
    require(r.returncode==0,phase+'-failed')
    try:return r.stdout.decode('utf-8','strict')
    except UnicodeError:raise p.Stop(phase+'-encoding') from None
class Device:
    def __init__(self):
        rows=[x.split() for x in command(['adb','devices'],'device-list').splitlines()[1:] if x.strip()]
        require(len(rows)==1 and len(rows[0])==2 and rows[0][1]=='device' and re.fullmatch(r'emulator-[0-9]+',rows[0][0]),'single-emulator-required')
        self.serial=rows[0][0]
    def adb(self,*a,phase='device-command',timeout=30):return command(['adb','-s',self.serial,*a],phase,timeout)
    def foreground(self):require(p.resumed_pointify(self.adb('shell','dumpsys','activity','activities',phase='foreground')),'own-foreground-required')
    def guest_guard(self):
        # Existing fresh stock emulator, no account, OIDC or guest administration.
        # Home can perform the existing bounded public catalog read; do not enter Community.
        require(self.adb('shell','id','-u').strip()=='2000','ordinary-shell-required')
        require(not self.adb('forward','--list',phase='forward-list').strip() and not self.adb('reverse','--list',phase='reverse-list').strip(),'device-forwarding-present')
    def tree(self):
        self.guest_guard(); self.foreground(); self.adb('shell','rm','-f',DUMP,phase='remove-old-dump')
        try:
            self.adb('shell','uiautomator','dump','--compressed',DUMP,phase='native-dump')
            raw=self.adb('shell','cat',DUMP,phase='native-read')
            require(0<len(raw)<=512000,'native-tree-bound'); root=ET.fromstring(raw)
            require(p.native(root),'native-tree-required'); require(not p.find(root,'My profile'),'unexpected-owner-profile'); self.foreground(); return root
        finally:
            primary=sys.exc_info()[0] is not None
            try:self.adb('shell','rm','-f',DUMP,phase='remove-dump')
            except p.Stop:
                if not primary:raise
    def tap(self,n,long=False):
        self.guest_guard(); self.foreground(); l,t,r,b=p.box(n); x,y=str((l+r)//2),str((t+b)//2)
        self.adb('shell','input',*(['swipe',x,y,x,y,'760'] if long else ['tap',x,y]),phase='navigation-input')
def node_shape(n):
    return {'class':CLASSES.get(n.get('class'),'other'),'bounds':p.box(n),'clickable':n.get('clickable')=='true','long':n.get('long-clickable')=='true','enabled':n.get('enabled')=='true','selected':n.get('selected') if n.get('selected') in ('true','false') else 'absent','checked':n.get('checked') if n.get('checked') in ('true','false') else 'absent','checkable':n.get('checkable') if n.get('checkable') in ('true','false') else 'absent'}
def witness(root,phase):
    parents=p.parent_map(root); out={}
    for label in LABELS:
        matches=p.find(root,label); rows=[]
        for n in matches[:6]:
            chain=[]
            for _ in range(4):
                if n is None or n.get('package')!=P:break
                chain.append(node_shape(n)); n=parents.get(n)
            rows.append(chain)
        out[label]={'count':min(len(matches),7),'rows':rows}
    print('native-editor-cross-witness='+phase+' '+json.dumps(out,separators=(',',':')),flush=True)
def long_action(root,label):
    parents=p.parent_map(root); found=set()
    for n in p.find(root,label):
        for _ in range(4):
            if n is None or n.get('package')!=P:break
            if n.get('clickable')=='true' or n.get('long-clickable')=='true':
                # Only the currently selected Home tab may serve as a non-clickable structural witness.
                home_selected=(label=='Home' and n.get('clickable')=='false' and n.get('selected')=='true')
                if (n.get('clickable')=='true' or home_selected) and n.get('enabled')=='true' and n.get('long-clickable')=='true' and p.box(n):found.add(n)
                break
            n=parents.get(n)
    return next(iter(found)) if len(found)==1 else None
def wait_scene(d,phase,predicate):
    last=None; end=time.monotonic()+45
    while time.monotonic()<end:
        last=d.tree()
        try:value=predicate(last)
        except p.Stop:
            witness(last,phase+'-ambiguous'); raise
        if value is not None:witness(last,phase); return value
        time.sleep(.7)
    if last is not None:witness(last,phase+'-timeout')
    raise p.Stop(phase+'-unconfirmed')
def pointers(t):
    nodes=[long_action(t,x) for x in ('Home','Pointers','Customize','Settings')]
    if any(x is None for x in nodes) or len(set(nodes))!=4:return None
    boxes=[p.box(n) for n in nodes]
    row=(max(b[1] for b in boxes)<min(b[3] for b in boxes) and all(a[2]<=b[0] or b[2]<=a[0] for i,a in enumerate(boxes) for b in boxes[i+1:]))
    rail=(max(b[0] for b in boxes)<min(b[2] for b in boxes) and all(a[3]<=b[1] or b[3]<=a[1] for i,a in enumerate(boxes) for b in boxes[i+1:]))
    return nodes[1] if row or rail else None
def selected_filter(t, caption):
    parents=p.parent_map(t); targets=set()
    for n in p.find(t,caption):
        for _ in range(4):
            if n is None or n.get('package')!=P:break
            if n.get('clickable')=='true' or n.get('long-clickable')=='true' or n.get('selected')=='true':
                if n.get('enabled')=='true' and n.get('selected')=='true' and n.get('long-clickable')=='false' and p.box(n):
                    targets.add(n)
                break
            n=parents.get(n)
    return next(iter(targets)) if len(targets)==1 else None
def editor(t):
    title=[n for n in p.find(t,'Make it yours') if n.get('text')=='Make it yours']
    return len(title)==1 and p.action(t,'Save') is not None and not p.find(t,'Save your design') and not p.find(t,'Publish cursor') and selected_filter(t,'My designs') is None
def cross_action(t):
    if not editor(t):return None
    return p.action(t,'Cross')
def run(apk,signer):
    p.verify_apk(apk,signer); d=Device()
    require(d.adb('shell','getprop','ro.kernel.qemu').strip()=='1' and d.adb('shell','am','get-current-user').strip()=='0','disposable-emulator-required')
    require(p.package_absent(d.adb('shell','pm','list','packages','--user','0')),'fresh-install-required')
    d.adb('shell','wm','size','1080x1920'); d.adb('shell','wm','density','320')
    d.guest_guard()
    print('native-editor-cross-mode=ordinary-fresh-guest; existing public catalog reads may occur',flush=True)
    d.adb('install',str(apk),phase='apk-install',timeout=90)
    installed=d.adb('shell','pm','path',P).strip(); require(re.fullmatch(r'package:/data/app/[^\r\n]+/base\.apk',installed),'installed-path-unconfirmed'); require(d.adb('shell','sha256sum',installed.removeprefix('package:')).split()[0]==p.APK_SHA,'installed-digest')
    d.guest_guard(); d.adb('shell','am','start','-W','-n',P+'/com.alroy.pointify.MainActivity',phase='launch')
    node=wait_scene(d,'home',pointers); d.tap(node,long=True)
    node=wait_scene(d,'library-before',lambda t:p.action(t,'My designs') if p.action(t,'Edit new cursor') is not None else None); d.tap(node)
    node=wait_scene(d,'library-my-designs',lambda t:p.action(t,'Edit new cursor') if selected_filter(t,'My designs') is not None else None); d.tap(node)
    wait_scene(d,'editor-open',lambda t:True if editor(t) else None)
    node=wait_scene(d,'cross-before',cross_action)
    d.tap(node)
    time.sleep(1); after=d.tree(); witness(after,'cross-after'); require(editor(after),'editor-lost-after-cross')
    time.sleep(2); settled=d.tree(); witness(settled,'cross-after-settled'); require(editor(settled),'editor-lost-after-cross-settled')
    print('native-editor-cross-diagnostic=one local Cross tap; no login, save or share',flush=True)
if __name__=='__main__':
    try:
        require(len(sys.argv)==3,'explicit-two-arguments-required'); run(Path(sys.argv[1]),sys.argv[2])
    except p.Stop as e:
        print('native-editor-cross-stop='+str(e),flush=True); sys.exit(1)
    except Exception:
        print('native-editor-cross-stop=bounded-unclassified-error',flush=True); sys.exit(1)
