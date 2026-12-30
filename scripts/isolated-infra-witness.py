#!/usr/bin/env python3
"""Infrastructure-only inside new bwrap network/PID/mount namespace; no app."""
import errno, hashlib, ipaddress, os, pathlib, re, socket, stat, subprocess, time

class Stop(Exception): pass

def need(ok,label):
    if not ok: raise Stop(label)

def command(argv,timeout=20,stdin=None):
    cp=subprocess.run(argv,input=stdin,stdout=subprocess.PIPE,stderr=subprocess.PIPE,close_fds=True,text=True,timeout=timeout)
    need(cp.returncode==0,'local-command-failed'); return cp.stdout

def check_ns():
    self_net=os.readlink('/proc/self/ns/net'); self_pid=os.readlink('/proc/self/ns/pid'); self_mnt=os.readlink('/proc/self/ns/mnt')
    need(self_net!=os.environ['OUTER_NET'] and self_pid!=os.environ['OUTER_PID'] and self_mnt!=os.environ['OUTER_MNT'],'host-namespace-not-separated')
    # Fresh namespace has no nonloopback interface, no route for external addresses.
    links=command(['ip','-o','link','show'])
    names=re.findall(r'(?m)^\d+: ([^:]+):',links)
    need(names==['lo'],'nonloopback-interface-present-or-unconfirmed')
    for family in ('-4','-6'):
        routes=command(['ip',family,'route','show','table','all'])
        for line in routes.splitlines():
            need(not line.startswith('default ') and ' dev lo ' in (' '+line+' '),'nonlocal-route-present')
            parts=line.split(); target=parts[1] if parts[0] in {'local','broadcast','unicast'} else parts[0]
            try: n=ipaddress.ip_network(target,strict=False)
            except ValueError: raise Stop('route-target-unconfirmed') from None
            need(n.subnet_of(ipaddress.ip_network('127.0.0.0/8')) if n.version==4 else n.subnet_of(ipaddress.ip_network('::1/128')),'route-not-loopback')
    for fam,dst in ((socket.AF_INET,('192.0.2.1',9)),(socket.AF_INET6,('2001:db8::1',9,0,0))):
        with socket.socket(fam,socket.SOCK_DGRAM) as sock:
            try: sock.connect(dst) # route selection only, no packet sent
            except OSError as exc: need(exc.errno in {errno.ENETUNREACH,errno.EHOSTUNREACH,errno.EADDRNOTAVAIL},'route-denial-unconfirmed')
            else: raise Stop('reserved-address-route-available')
    # No inherited sockets or elevated capabilities on the harness or its child processes.
    for p in pathlib.Path('/proc').iterdir():
        if not p.name.isdigit(): continue
        try:
            net=os.readlink(p/'ns/net'); pid=os.readlink(p/'ns/pid'); mnt=os.readlink(p/'ns/mnt'); status=(p/'status').read_text()
        except FileNotFoundError: continue
        need(net==self_net and pid==self_pid and mnt==self_mnt,'process-tree-namespace-mismatch')
        need(re.search(r'(?m)^CapEff:\s+0+$',status) is not None and re.search(r'(?m)^NoNewPrivs:\s+1$',status) is not None,'process-tree-privilege-unconfirmed')
    require_fd_contract()
    for fd in pathlib.Path('/proc/self/fd').iterdir():
        try: dest=os.readlink(fd)
        except FileNotFoundError: continue
        need(fd.name in {'0','1','2'},'unexpected-inherited-harness-fd')
    need(not any(pathlib.Path(p).exists() for p in ('/run/docker.sock','/var/run/docker.sock','/run/dbus/system_bus_socket','/run/systemd/resolve/io.systemd.Resolve','/root/.config','/root/.ssh','/etc/resolv.conf')),'host-service-path-exposed')

def require_fd_contract():
    need(os.readlink('/proc/self/fd/0')=='/dev/null' and all(re.fullmatch(r'pipe:\[\d+\]',os.readlink('/proc/self/fd/'+n)) for n in ('1','2')),'stdio-contract-unconfirmed')

MOUNTS=('/usr/bin','/usr/lib','/usr/lib64','/usr/share','/usr/libexec','/sdk','/java','/sys/devices/system/cpu','/etc/ld.so.cache','/witness.py')

def scan_tree(root):
    def check(path):
        mode=path.lstat().st_mode
        need(stat.S_ISREG(mode) or stat.S_ISDIR(mode) or stat.S_ISLNK(mode),'mounted-runtime-special-file')
    check(root)
    if root.is_dir():
        def fail(_): raise Stop('mounted-runtime-unreadable')
        for directory, dirs, files in os.walk(root,followlinks=False,onerror=fail):
            for entry in dirs+files: check(pathlib.Path(directory)/entry)

def mounted_view():
    records=[]
    for line in pathlib.Path('/proc/self/mountinfo').read_text().splitlines():
        left,sep,right=line.partition(' - '); fields=left.split()
        need(bool(sep) and len(fields)>=6,'mountinfo-unconfirmed')
        records.append((fields[4],fields[5].split(',')))
    for path in MOUNTS:
        target=pathlib.Path(path)
        need(sum(n==path and 'ro' in flags for n,flags in records)==1,'runtime-mount-not-readonly')
        need(not any(n.startswith(path+'/') for n,_ in records),'nested-runtime-mount-unconfirmed')
        scan_tree(target)
    need(hashlib.sha256(pathlib.Path('/witness.py').read_bytes()).hexdigest()==os.environ['WITNESS_SHA'],'witness-byte-mismatch')
    need(sum(n=='/dev/shm' and 'rw' in flags for n,flags in records)==1 and pathlib.Path('/dev/shm').is_dir(),'private-shm-unconfirmed')
    need(not os.access('/sdk',os.W_OK) and not os.access('/java',os.W_OK),'runtime-mount-writable')

def adb(*args):
    check_ns(); return command(['/sdk/platform-tools/adb',*args],timeout=35)

def main():
    need(os.getuid()!=0,'sandbox-root-not-allowed')
    need(set(os.environ)<= {'PATH','HOME','TMPDIR','ANDROID_HOME','ANDROID_SDK_ROOT','ANDROID_USER_HOME','ANDROID_AVD_HOME','ANDROID_TMP','JAVA_HOME','LANG','LC_ALL','OUTER_NET','OUTER_PID','OUTER_MNT','WITNESS_SHA'},'environment-not-sanitized')
    pathlib.Path('/work/.android').mkdir(); pathlib.Path('/work/avd').mkdir(); pathlib.Path('/tmp/android').mkdir()
    check_ns(); mounted_view(); print('infra-pass=namespace-route-process-initial',flush=True)
    # SDK already prefetched on host; no sdkmanager/download here.
    command(['/sdk/cmdline-tools/latest/bin/avdmanager','create','avd','-n','pointify_infra','-k','system-images;android-35;google_apis;x86_64','--force'],timeout=90,stdin='no\n')
    check_ns(); command(['/sdk/platform-tools/adb','start-server']); check_ns()
    proc=subprocess.Popen(['/sdk/emulator/emulator','-avd','pointify_infra','-no-window','-gpu','swiftshader_indirect','-no-snapshot','-noaudio','-no-boot-anim','-accel','on'],stdin=subprocess.DEVNULL,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,close_fds=True)
    try:
        end=time.monotonic()+210
        while time.monotonic()<end:
            need(proc.poll() is None,'emulator-stopped-before-boot'); check_ns()
            devices=adb('devices').splitlines(); active=[x for x in devices if re.fullmatch(r'emulator-\d+\s+device',x)]
            if len(active)==1:
                if adb('shell','getprop','sys.boot_completed').strip()=='1': break
            else: need(not any('device' in x and not x.startswith('List of devices') for x in devices),'unexpected-adb-device')
            time.sleep(2)
        else: raise Stop('emulator-boot-timeout')
        check_ns(); need(adb('shell','id','-u').strip()=='2000','guest-shell-not-ordinary'); need(adb('shell','am','get-current-user').strip()=='0','wrong-guest-user')
        need(adb('forward','--list').strip()=='' and adb('reverse','--list').strip()=='','unexpected-adb-forward-reverse')
        need('package:com.alroy.pointify.preview' not in adb('shell','pm','list','packages','--user','0').splitlines(),'app-unexpectedly-installed')
        names=[]
        for p in pathlib.Path('/proc').iterdir():
            if p.name.isdigit():
                try: names.append((p/'comm').read_text().strip())
                except FileNotFoundError: pass
        need(any(n.startswith('qemu-system') for n in names) and 'adb' in names and any(n.startswith('netsimd') for n in names),'emulator-adb-netsim-process-proof-missing')
        # Guest switches as defense in depth; registry data remains UNKNOWN unless exact zero.
        adb('shell','cmd','connectivity','airplane-mode','enable'); adb('shell','svc','wifi','disable'); adb('shell','svc','data','disable')
        for _ in range(15):
            reg=adb('shell','dumpsys','telephony.registry'); power=re.findall(r'(?m)^\s*mRadioPowerState=([012])\s*$',reg.split('local logs:',1)[0]); data=re.findall(r'(?m)^\s*mDataConnectionState=(-1|[0-5])\s*$',reg.split('local logs:',1)[0]);
            if power==['0']: break
            time.sleep(1)
        need(len(data)>0,'guest-telephony-observation-unconfirmed')
        cls='NOT_DISCONNECTED' if any(v in '12345' for v in data) else ('UNKNOWN' if '-1' in data else 'DISCONNECTED')
        print('infra-radio='+cls,flush=True) # never use as proof of offline
        need(power==['0'] and cls!='NOT_DISCONNECTED','guest-radio-or-connection-active')
        need(adb('shell','settings','get','global','airplane_mode_on').strip()=='1' and adb('shell','settings','get','global','wifi_on').strip()=='0','guest-switches-unconfirmed')
        check_ns(); print('infra-pass=isolated-emulator-adb-process-tree-no-app',flush=True)
    finally:
        proc.terminate()
        try: proc.wait(timeout=10)
        except subprocess.TimeoutExpired: proc.kill(); proc.wait()

if __name__=='__main__':
    try: main()
    except (Stop, OSError, subprocess.TimeoutExpired) as exc:
        print('infra-stop='+str(exc) if isinstance(exc,Stop) else 'infra-stop=local-capability-or-timeout',flush=True); raise SystemExit(1)
