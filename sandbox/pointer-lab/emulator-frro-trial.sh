#!/usr/bin/env bash
set -euo pipefail
serial="${ANDROID_SERIAL:-}"
[[ "$serial" == emulator-* ]] || { echo "Disposable emulator required"; exit 1; }
adb -s "$serial" shell getprop ro.kernel.qemu | grep -q '^1'
adb -s "$serial" shell getprop ro.build.type | grep -Eq '^(userdebug|eng)'
adb -s "$serial" root
adb -s "$serial" wait-for-device
adb -s "$serial" shell id -u | tr -d '\r' | grep -qx 0
[[ "$(adb -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')" == 36 ]]
[[ "$(adb -s "$serial" shell getenforce | tr -d '\r')" == Enforcing ]]
initial_pid="$(adb -s "$serial" shell pidof system_server | tr -d '\r')"
[[ -n "$initial_pid" ]]
adb -s "$serial" shell getprop ro.build.fingerprint
adb -s "$serial" shell wm density | tr -d '\r' | tee /tmp/pointify-lab-density
grep -qx "Physical density: 160" /tmp/pointify-lab-density
if grep -q "Override density:" /tmp/pointify-lab-density; then echo "Unexpected density override"; exit 1; fi
adb -s "$serial" install sandbox/pointer-lab/app/build/outputs/apk/debug/app-debug.apk
apk="$(adb -s "$serial" shell pm path com.alroy.pointify.sandbox | tr -d '\r' | sed -n 's/^package://p' | head -1)"
[[ "$apk" =~ ^/data/app/[a-zA-Z0-9_./=~+-]+/base\.apk$ ]]
collect_logs() {
  echo "=== SELinux audit (read-only) ===" | tee -a frro-trial.log
  adb -s "$serial" shell getenforce 2>&1 | tee -a frro-trial.log || true
  adb -s "$serial" shell dmesg 2>&1 | grep -Ei 'avc:.*denied|idmap2|audit:|permission denied' | tail -100 | tee -a frro-trial.log || true
  adb -s "$serial" logcat -b all -d -t 3000 2>&1 | grep -Ei 'avc:.*denied|idmap2d|audit.*denied' | tail -100 | tee -a frro-trial.log || true
  echo "=== Android crash buffer ===" | tee -a frro-trial.log
  adb -s "$serial" logcat -b crash -d 2>&1 | tee -a frro-trial.log || true
  echo "=== Overlay / native diagnostic logs ===" | tee -a frro-trial.log
  adb -s "$serial" logcat -d -t 2000 -s AndroidRuntime:E OverlayManager:V OverlayManagerService:V idmap2:V idmap2d:V libc:F DEBUG:F 2>&1 | tee -a frro-trial.log || true
}
trap collect_logs EXIT
mkdir -p frro-visual
adb -s "$serial" shell am start -W -a android.settings.SETTINGS
sleep 3
adb -s "$serial" shell dumpsys activity activities > frro-visual/activity-before.txt
adb -s "$serial" exec-out screencap -p > frro-visual/00-no-mouse.png
adb -s "$serial" shell command -v uinput
# Extend the already proven relative mouse stream for baseline, 45s active and rollback.
python3 - <<'PY'
import json
from pathlib import Path
source = Path('sandbox/pointer-vector/mouse-events.json').read_text().splitlines()
registration = json.loads(source[0])
events = [registration, {"id":1,"command":"delay","duration":3000}]
for i in range(140):
    sign = 1 if i % 2 == 0 else -1
    events.extend([{"id":1,"command":"inject","events":[2,0,12*sign,2,1,8*sign,0,0,0]},
                   {"id":1,"command":"delay","duration":1000}])
Path('/tmp/frro-mouse.json').write_text('\n'.join(map(json.dumps, events))+'\n')
PY
adb -s "$serial" push /tmp/frro-mouse.json /data/local/tmp/frro-mouse.json
adb -s "$serial" shell uinput /data/local/tmp/frro-mouse.json > frro-visual/mouse.log 2>&1 &
mouse_pid=$!
sleep 6
kill -0 "$mouse_pid"
adb -s "$serial" shell dumpsys input > frro-visual/input-before.txt
grep -Fq 'Pointify Lab Relative Mouse' frro-visual/input-before.txt
capture() {
  local phase="$1"
  for i in 1 2 3; do
    kill -0 "$mouse_pid"
    adb -s "$serial" exec-out screencap -p > "frro-visual/$phase-$i.png"
    [[ -s "frro-visual/$phase-$i.png" ]]
    sleep 1
  done
}
capture 01-original
: > frro-trial.log
adb -s "$serial" shell "CLASSPATH='$apk' /system/bin/app_process /system/bin com.alroy.pointify.sandbox.EmulatorFrroTrial" > frro-trial.log 2>&1 &
trial_pid=$!
opened=false
for i in $(seq 1 30); do
  if grep -q '^VISUAL_WINDOW_OPEN=true' frro-trial.log; then opened=true; break; fi
  if ! kill -0 "$trial_pid" 2>/dev/null; then break; fi
  sleep 1
done
if [[ "$opened" != true ]]; then cat frro-trial.log; wait "$trial_pid" || true; exit 1; fi
sleep 3
capture 02-active-early
adb -s "$serial" shell dumpsys input > frro-visual/input-active.txt
adb -s "$serial" shell dumpsys activity activities > frro-visual/activity-active.txt
sleep 12
capture 03-active-late
wait "$trial_pid" || { cat frro-trial.log; exit 1; }
cat frro-trial.log
sleep 3
capture 04-restored
adb -s "$serial" shell dumpsys input > frro-visual/input-restored.txt
adb -s "$serial" shell dumpsys activity activities > frro-visual/activity-restored.txt
kill "$mouse_pid" 2>/dev/null || true
wait "$mouse_pid" 2>/dev/null || true
adb -s "$serial" shell rm -f /data/local/tmp/frro-mouse.json
grep -qx 'VISUAL_WINDOW_OPEN=true' frro-trial.log
grep -qx 'VISUAL_WINDOW_CLOSED=true' frro-trial.log
echo "VISUAL_EVIDENCE_CAPTURED=true (image review required)" | tee -a frro-trial.log
grep -qx 'SCALAR_REGISTERED=true' frro-trial.log
grep -qx 'FRAMEWORK_ASSET_FD_READY=true' frro-trial.log
grep -qx 'LOOKUP_CHANGED=true' frro-trial.log
[[ "$(grep -cx 'REMOVED=true' frro-trial.log)" == 2 ]]
[[ "$(grep -cx 'BASELINE_RESTORED=true' frro-trial.log)" == 2 ]]

[[ "$(adb -s "$serial" shell pidof system_server | tr -d '\r')" == "$initial_pid" ]]
[[ "$(adb -s "$serial" shell getenforce | tr -d '\r')" == Enforcing ]]
echo "FRRO_D3_RESOURCE_ROLLBACK_AND_CAPTURE_VERIFIED=true" | tee -a frro-trial.log
