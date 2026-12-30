#!/usr/bin/env python3
"""Source-only proposal; accepts verified local SDK/JDK, no network/download/app.
Must be reviewed and invoked only on exact disposable hosted runner job.
"""
import fcntl, hashlib, os, pathlib, re, stat, subprocess, sys

def require(ok, label):
    if not ok: raise SystemExit('infra-stop=' + label)

def main():
    require(len(sys.argv)==3,'arguments-sdk-jdk-only')
    require(os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('RUNNER_ENVIRONMENT')=='github-hosted' and os.environ.get('GITHUB_REPOSITORY')=='alroy214/Pointify' and os.environ.get('GITHUB_REPOSITORY_ID')=='1485379041' and os.environ.get('GITHUB_ACTOR_ID')=='31711733' and os.environ.get('GITHUB_REF')=='refs/heads/review/native-2428-netns-capability' and os.environ.get('GITHUB_EVENT_NAME')=='push' and os.environ.get('GITHUB_RUN_ATTEMPT')=='1' and os.environ.get('GITHUB_SHA')==os.environ.get('GITHUB_WORKFLOW_SHA') and os.environ.get('GITHUB_WORKFLOW_REF')=='alroy214/Pointify/.github/workflows/review-native-2428-netns-capability.yml@refs/heads/review/native-2428-netns-capability','exact-hosted-run')
    require(not any(k in os.environ for k in ('ACTIONS_ID_TOKEN_REQUEST_URL','POINTIFY_PIXEL_OTTER_EMAIL','POINTIFY_PIXEL_OTTER_PASSWORD')),'protected-context')
    require(os.getuid()!=0,'ordinary-runner-required')
    sdk, java = [pathlib.Path(x).resolve(strict=True) for x in sys.argv[1:]]
    runner_temp=pathlib.Path(os.environ['RUNNER_TEMP']).resolve(strict=True)
    require(sdk==pathlib.Path('/opt/pointify-netns-pinned/sdk') and sdk.is_dir() and java==pathlib.Path('/opt/pointify-netns-pinned/jdk') and java.is_dir(),'sdk-jdk-paths')
    require(os.environ.get('ANDROID_HOME')==str(sdk) and os.environ.get('JAVA_HOME_17_X64')==str(java),'exact-pinned-runtime-environment')
    require(re.search(r'(?m)^Pkg.Revision\s*=\s*37\.3\.10\s*$',(sdk/'emulator/source.properties').read_text()) is not None,'emulator-revision-unconfirmed')
    require((sdk/'emulator/emulator').is_file() and (sdk/'platform-tools/adb').is_file() and (sdk/'cmdline-tools/latest/bin/avdmanager').is_file() and (sdk/'system-images/android-35/google_apis/x86_64/system.img').is_file() and (java/'bin/java').is_file(),'prefetched-components')
    require(stat.S_ISCHR(os.stat('/dev/kvm').st_mode) and os.access('/dev/kvm',os.R_OK|os.W_OK),'kvm-unavailable')
    bwrap='/usr/bin/bwrap'; require(os.access(bwrap,os.X_OK),'bubblewrap-unavailable')
    # Mount only static runtime components, not host /run,/tmp,/home,/var or /etc.
    # Refuse any filesystem pathname sockets in the explicit read-only roots.
    roots=[pathlib.Path(p) for p in ('/usr/bin','/usr/lib','/usr/lib64','/usr/share','/usr/libexec')]+[sdk,java]
    require(all(p.is_dir() and p.resolve()==p for p in roots),'exact-runtime-roots-required')
    require(all(a!=b and a not in b.parents and b not in a.parents for i,a in enumerate(roots) for b in roots[i+1:]),'runtime-roots-overlap')
    cpu=pathlib.Path('/sys/devices/system/cpu'); cache=pathlib.Path('/etc/ld.so.cache')
    require(cpu.is_dir() and cache.is_file() and not cache.is_symlink(),'cpu-cache-preflight')
    def safe(path):
        st=path.lstat(); mode=st.st_mode
        require(stat.S_ISREG(mode) or stat.S_ISDIR(mode) or stat.S_ISLNK(mode),'runtime-tree-special-file')
        # Static prefetched roots must be immutable to the unprivileged runner;
        # system root owner trusted, no group/other write, no mutable runner-owned files.
        require(st.st_uid==0 and (stat.S_ISLNK(mode) or (not (mode & 0o022) and not os.access(path,os.W_OK))),'runtime-root-mutable-or-untrusted')
    for root in roots+[cpu,cache]:
        safe(root)
        if root.is_dir():
            def fail(_): raise SystemExit('infra-stop=runtime-tree-unreadable')
            for directory, dirs, names in os.walk(root,followlinks=False,onerror=fail):
                for name in names+dirs: safe(pathlib.Path(directory)/name)
    require(pathlib.Path('/proc/self/ns/user').exists() and pathlib.Path('/proc/self/ns/net').exists() and pathlib.Path('/proc/self/ns/mnt').exists(),'namespace-kernel-support-unconfirmed')
    # Both host namespace IDs are nonsecret; assert child is not the host.
    outer_net=os.readlink('/proc/self/ns/net'); outer_pid=os.readlink('/proc/self/ns/pid'); outer_mnt=os.readlink('/proc/self/ns/mnt')
    child_src=pathlib.Path(__file__).with_name('isolated-infra-witness.py').resolve(strict=True)
    source=child_src.read_bytes(); child_sha='d9d6d47cbc8125982f71401280686a26bc92229e1835f3d61eea4643a60c7e99'
    require(hashlib.sha256(source).hexdigest()==child_sha,'child-source-digest-mismatch')
    # Sealed anonymous FD, consumed only by bwrap --ro-bind-data. No shared writable source file.
    fd=os.memfd_create('pointify-infra-witness',os.MFD_CLOEXEC|os.MFD_ALLOW_SEALING)
    try:
        require(os.write(fd,source)==len(source),'sealed-source-write-failed'); os.lseek(fd,0,os.SEEK_SET)
        fcntl.fcntl(fd,fcntl.F_ADD_SEALS,fcntl.F_SEAL_SEAL|fcntl.F_SEAL_SHRINK|fcntl.F_SEAL_GROW|fcntl.F_SEAL_WRITE)
        require(fcntl.fcntl(fd,fcntl.F_GET_SEALS)==(fcntl.F_SEAL_SEAL|fcntl.F_SEAL_SHRINK|fcntl.F_SEAL_GROW|fcntl.F_SEAL_WRITE),'source-seal-unconfirmed')
        # New root namespace; no host account files, checkout, tokens, sockets or proxies.
        args=[bwrap,'--unshare-user','--unshare-net','--unshare-pid','--unshare-ipc','--unshare-uts','--disable-userns','--assert-userns-disabled','--cap-drop','ALL','--die-with-parent','--new-session','--clearenv','--proc','/proc','--dev','/dev','--tmpfs','/dev/shm','--dev-bind','/dev/kvm','/dev/kvm','--tmpfs','/tmp','--tmpfs','/run','--tmpfs','/var','--tmpfs','/home','--tmpfs','/etc','--dir','/work','--dir','/sys','--ro-bind','/sys/devices/system/cpu','/sys/devices/system/cpu','--symlink','usr/bin','/bin','--symlink','usr/lib','/lib','--symlink','usr/lib64','/lib64','--ro-bind','/etc/ld.so.cache','/etc/ld.so.cache']
        for root in roots[:-2]: args+=['--ro-bind',str(root),str(root)]
        args+=['--ro-bind',str(sdk),'/sdk','--ro-bind',str(java),'/java','--ro-bind-data',str(fd),'/witness.py','--chdir','/work']
        env={'PATH':'/usr/bin:/bin:/sdk/platform-tools:/sdk/emulator','HOME':'/work','TMPDIR':'/tmp','ANDROID_HOME':'/sdk','ANDROID_SDK_ROOT':'/sdk','ANDROID_USER_HOME':'/work/.android','ANDROID_AVD_HOME':'/work/avd','ANDROID_TMP':'/tmp/android','JAVA_HOME':'/java','LANG':'C.UTF-8','LC_ALL':'C.UTF-8','OUTER_NET':outer_net,'OUTER_PID':outer_pid,'OUTER_MNT':outer_mnt,'WITNESS_SHA':child_sha}
        for k,v in env.items(): args+=['--setenv',k,v]
        args+=['/usr/bin/python3','/witness.py']
        try: cp=subprocess.run(args,stdin=subprocess.DEVNULL,stdout=subprocess.PIPE,stderr=subprocess.PIPE,env={'PATH':'/usr/bin:/bin','LANG':'C'},close_fds=True,pass_fds=(fd,),timeout=480,text=True)
        except subprocess.TimeoutExpired: raise SystemExit('infra-stop=namespace-timeout') from None
        # Only explicitly masked lines cross the boundary; never relay guest dumps or emulator logs.
        allowed=('infra-pass=isolated-emulator-adb-process-tree-no-app', 'infra-pass=namespace-route-process-initial', 'infra-radio=DISCONNECTED', 'infra-radio=NOT_DISCONNECTED', 'infra-radio=UNKNOWN', 'infra-stop=app-unexpectedly-installed', 'infra-stop=emulator-adb-netsim-process-proof-missing', 'infra-stop=emulator-boot-timeout', 'infra-stop=emulator-stopped-before-boot', 'infra-stop=environment-not-sanitized', 'infra-stop=guest-radio-or-connection-active', 'infra-stop=guest-shell-not-ordinary', 'infra-stop=guest-switches-unconfirmed', 'infra-stop=guest-telephony-observation-unconfirmed', 'infra-stop=host-namespace-not-separated', 'infra-stop=host-service-path-exposed', 'infra-stop=local-capability-or-timeout', 'infra-stop=local-command-failed', 'infra-stop=mounted-runtime-special-file', 'infra-stop=mounted-runtime-unreadable', 'infra-stop=mountinfo-unconfirmed', 'infra-stop=nested-runtime-mount-unconfirmed', 'infra-stop=nonlocal-route-present', 'infra-stop=nonloopback-interface-present-or-unconfirmed', 'infra-stop=private-shm-unconfirmed', 'infra-stop=process-tree-namespace-mismatch', 'infra-stop=process-tree-privilege-unconfirmed', 'infra-stop=reserved-address-route-available', 'infra-stop=route-denial-unconfirmed', 'infra-stop=route-not-loopback', 'infra-stop=route-target-unconfirmed', 'infra-stop=runtime-mount-not-readonly', 'infra-stop=runtime-mount-writable', 'infra-stop=sandbox-root-not-allowed', 'infra-stop=stdio-contract-unconfirmed', 'infra-stop=unexpected-adb-device', 'infra-stop=unexpected-adb-forward-reverse', 'infra-stop=unexpected-inherited-harness-fd', 'infra-stop=witness-byte-mismatch', 'infra-stop=wrong-guest-user')
        lines=cp.stdout.splitlines()
        require(len(lines)<=8 and all(line in allowed for line in lines),'masked-output-invalid')
        for line in lines: print(line,flush=True)
        require(cp.returncode==0,'namespace-child-or-capability-failed')
        require(cp.stdout.splitlines().count('infra-pass=isolated-emulator-adb-process-tree-no-app')==1,'terminal-proof-missing')

    finally: os.close(fd)

if __name__=='__main__':
    try: main()
    except (OSError,ValueError): raise SystemExit('infra-stop=launcher-capability-unconfirmed') from None
