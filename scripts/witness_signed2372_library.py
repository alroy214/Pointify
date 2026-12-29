import json, re, subprocess, sys, time, xml.etree.ElementTree as ET
from pathlib import Path
sys.path.insert(0,str(Path.cwd()/'reviewed-qa'/'scripts'))
import rehearse_signed2372_local_only as p
P=p.PACKAGE
LABELS=('Home','Pointers','Customize','Settings','Back','Edit new cursor','All','My designs','Favorites','Suggested','Nothing here yet','Make it personal','Make it yours','Save','My profile')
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
        self.firewall_verified=False
    def adb(self,*a,phase='device-command',timeout=30):return command(['adb','-s',self.serial,*a],phase,timeout)
    def foreground(self):require(p.resumed_pointify(self.adb('shell','dumpsys','activity','activities',phase='foreground')),'own-foreground-required')
    def verify_guest(self, uid):
        rows=[x.split() for x in command(['adb','devices'],'device-list').splitlines()[1:] if x.strip()]
        require(rows==[[self.serial,'device']],'same-disposable-guest-required')
        require(self.adb('shell','getprop','ro.kernel.qemu').strip()=='1' and self.adb('shell','am','get-current-user').strip()=='0','disposable-emulator-required')
        require(self.adb('shell','getprop','ro.build.version.sdk').strip()=='35' and self.adb('shell','getprop','ro.build.type').strip() in ('userdebug','eng') and self.adb('shell','getprop','ro.debuggable').strip()=='1','api35-debug-guest-required')
        require(self.adb('shell','id','-u').strip()==uid,'guest-shell-uid-unconfirmed')
    def links_up(self):
        names=[]
        for line in self.adb('shell','ip','-o','link','show','up',phase='guest-active-links').splitlines():
            m=re.match(r'^\s*\d+: ([A-Za-z0-9_.-]{1,15})(?:@[A-Za-z0-9_.-]{1,15})?: <[^>]+>',line)
            require(m is not None,'guest-link-format')
            names.append(m.group(1))
        require(1<=len(names)<=16 and len(set(names))==len(names) and 'lo' in names,'guest-link-bound')
        return set(names)
    def configure_isolation(self):
        # Temporary administration of the fresh disposable emulator only, before APK install.
        # No host firewall, physical device, user account, or app elevation.
        self.verify_guest('2000')
        self.adb('root',phase='guest-root')
        try:
            self.adb('wait-for-device',phase='guest-root-reconnect',timeout=30)
            self.verify_guest('0')
            for tool,reason in (('iptables','icmp-port-unreachable'),('ip6tables','icmp6-port-unreachable')):
                rule=('!','-o','lo','-j','REJECT','--reject-with',reason)
                self.adb('shell',tool,'-w','5','-I','OUTPUT','1',*rule,phase='guest-firewall-install')
                self.adb('shell',tool,'-w','5','-C','OUTPUT',*rule,phase='guest-firewall-check')
                lines=self.adb('shell',tool,'-w','5','-S','OUTPUT',phase='guest-firewall-readback').splitlines()
                actual=[line.split() for line in lines if line.startswith('-A OUTPUT ')]
                require(bool(actual) and actual[0]==['-A','OUTPUT',*rule],'guest-firewall-first-rule-unconfirmed')
            for name in sorted(self.links_up()-{'lo'}):
                self.adb('shell','ip','link','set','dev',name,'down',phase='guest-link-down')
            require(self.links_up()=={'lo'},'nonloopback-interface-up')
            self.firewall_verified=True
        finally:
            primary=sys.exc_info()[0] is not None
            try:
                self.adb('unroot',phase='guest-unroot')
                self.adb('wait-for-device',phase='guest-unroot-reconnect',timeout=30)
            except p.Stop:
                if not primary:raise
        self.verify_guest('2000')
    def isolation(self):
        require(self.firewall_verified and self.adb('shell','id','-u').strip()=='2000','guest-firewall-and-unroot-required')
        require(not self.adb('forward','--list',phase='forward-list').strip() and not self.adb('reverse','--list',phase='reverse-list').strip(),'device-forwarding-present')
        require(self.adb('shell','settings','get','global','airplane_mode_on').strip()=='1','airplane-mode-not-on')
        require(self.adb('shell','settings','get','global','wifi_on').strip()=='0','wifi-not-off')
        require(self.links_up()=={'lo'},'nonloopback-interface-up')
        for family in ('-4','-6'):
            for line in self.adb('shell','ip',family,'route','show','table','all',phase='guest-route-read').splitlines():
                if not p.forwarding_default(line):continue
                words=line.split(); require(words.count('dev')==1,'guest-default-interface-unconfirmed')
                index=words.index('dev')
                require(index+1<len(words) and re.fullmatch(r'[A-Za-z0-9_.-]{1,15}',words[index+1]) and words[index+1]!='lo' and 'linkdown' in words,'active-forwarding-default-'+family)
                # Stale linkdown route only: all nonloopback links are down, and
                # both first OUTPUT reject rules were verified before unroot.
        require(p.no_active_default(self.adb('shell','dumpsys','connectivity')),'active-default-network')
    def tree(self):
        self.isolation(); self.foreground(); self.adb('shell','rm','-f',DUMP,phase='remove-old-dump')
        try:
            self.adb('shell','uiautomator','dump','--compressed',DUMP,phase='native-dump')
            raw=self.adb('shell','cat',DUMP,phase='native-read')
            require(0<len(raw)<=512000,'native-tree-bound'); root=ET.fromstring(raw)
            require(p.native(root),'native-tree-required'); self.foreground(); return root
        finally:
            primary=sys.exc_info()[0] is not None
            try:self.adb('shell','rm','-f',DUMP,phase='remove-dump')
            except p.Stop:
                if not primary:raise
    def tap(self,n,long=False):
        self.isolation(); self.foreground(); l,t,r,b=p.box(n); x,y=str((l+r)//2),str((t+b)//2)
        self.adb('shell','input',*(['swipe',x,y,x,y,'760'] if long else ['tap',x,y]),phase='navigation-input')
def node_shape(n):
    return {'class':CLASSES.get(n.get('class'),'other'),'bounds':p.box(n),'clickable':n.get('clickable')=='true','long':n.get('long-clickable')=='true','enabled':n.get('enabled')=='true','selected':n.get('selected') if n.get('selected') in ('true','false') else 'absent'}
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
    print('native-library-witness='+phase+' '+json.dumps(out,separators=(',',':')),flush=True)
def long_action(root,label):
    parents=p.parent_map(root); found=set()
    for n in p.find(root,label):
        for _ in range(4):
            if n is None or n.get('package')!=P:break
            if n.get('clickable')=='true' or n.get('long-clickable')=='true':
                if n.get('clickable')=='true' and n.get('enabled')=='true' and n.get('long-clickable')=='true' and p.box(n):found.add(n)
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
def run(apk,signer):
    p.verify_apk(apk,signer); d=Device()
    require(d.adb('shell','getprop','ro.kernel.qemu').strip()=='1' and d.adb('shell','am','get-current-user').strip()=='0','disposable-emulator-required')
    require(p.package_absent(d.adb('shell','pm','list','packages','--user','0')),'fresh-install-required')
    d.adb('shell','wm','size','1080x1920'); d.adb('shell','wm','density','320')
    d.adb('shell','cmd','connectivity','airplane-mode','enable'); d.adb('shell','svc','wifi','disable'); d.adb('shell','svc','data','disable')
    d.configure_isolation(); d.isolation()
    print('native-library-isolation=confirmed',flush=True)
    d.adb('install',str(apk),phase='apk-install',timeout=90)
    installed=d.adb('shell','pm','path',P).strip(); require(re.fullmatch(r'package:/data/app/[^\r\n]+/base\.apk',installed),'installed-path-unconfirmed'); require(d.adb('shell','sha256sum',installed.removeprefix('package:')).split()[0]==p.APK_SHA,'installed-digest')
    d.isolation(); d.adb('shell','am','start','-W','-n',P+'/com.alroy.pointify.MainActivity',phase='launch')
    node=wait_scene(d,'home',pointers); d.tap(node,long=True)
    node=wait_scene(d,'library-before',lambda t:p.action(t,'My designs') if p.action(t,'Edit new cursor') is not None else None); d.tap(node)
    time.sleep(1); witness(d.tree(),'library-after'); time.sleep(2); witness(d.tree(),'library-after-settled')
    print('native-library-diagnostic=observed-only; no login, create, save or share',flush=True)
if __name__=='__main__':
    try:
        require(len(sys.argv)==3,'explicit-two-arguments-required'); run(Path(sys.argv[1]),sys.argv[2])
    except p.Stop as e:
        print('native-library-stop='+str(e),flush=True); sys.exit(1)
    except Exception:
        print('native-library-stop=bounded-unclassified-error',flush=True); sys.exit(1)
