#!/usr/bin/env bash
set -euo pipefail
serial="${ANDROID_SERIAL:-}"
[[ "$serial" == emulator-* ]] || { echo "Disposable emulator required"; exit 1; }
adb -s "$serial" shell getprop ro.kernel.qemu | grep -q '^1'
adb -s "$serial" shell getprop ro.build.type | grep -Eq '^(userdebug|eng)'
# Emulator boot_completed can precede adbd root readiness.
mkdir -p frro-visual
exec > >(tee -a frro-visual/bootstrap.log) 2>&1
echo "PHASE=adb-root-readiness"
root_ready=false
for attempt in $(seq 1 6); do
  echo "ROOT_ATTEMPT=$attempt"
  if timeout 20 adb -s "$serial" wait-for-device && timeout 20 adb -s "$serial" root; then
    if timeout 20 adb -s "$serial" wait-for-device && [[ "$(adb -s "$serial" shell id -u | tr -d '\r')" == 0 ]]; then
      root_ready=true
      break
    fi
  fi
  sleep 3
done
if [[ "$root_ready" != true ]]; then
  adb devices -l
  echo "ROOT_READINESS_FAILED"
  exit 1
fi
echo "ROOT_READY=true"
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
mkdir -p frro-visual
large="$(adb -s "$serial" shell settings --user 0 get secure accessibility_large_pointer_icon | tr -d '\r')"
case "$large" in null|0) ;; *) echo "D6_NOT_APPLICABLE=large_pointer_baseline"; exit 1;; esac
key=pointer_scale
original_setting="$(adb -s "$serial" shell settings --user 0 get system "$key" | tr -d '\r')"
case "$original_setting" in null|1|1.0|1.00) ;; *) echo "D6_NOT_APPLICABLE=unexpected_initial_scale"; exit 1;; esac
adb -s "$serial" shell "CLASSPATH='$apk' /system/bin/app_process /system/bin com.alroy.pointify.sandbox.EmulatorFrroTrial '$apk' probe mdpi" | tee frro-visual/vector-probe.log
grep -qx 'VECTOR_CURSORS=true' frro-visual/vector-probe.log
grep -qx 'VECTOR_A11Y=true' frro-visual/vector-probe.log
adb -s "$serial" shell cmd activity help > frro-visual/activity-help.txt
grep -Fq 'update-appinfo' frro-visual/activity-help.txt
adb -s "$serial" shell cmd resources help > frro-visual/resources-help.txt 2>&1 || true
adb -s "$serial" shell cmd overlay lookup --user 0 android android:drawable/pointer_arrow_vector | tee -a frro-visual/vector-probe.log
: > frro-trial.log
restore_setting() {
  if [[ "$original_setting" == null ]]; then
    adb -s "$serial" shell settings --user 0 delete system "$key"
  else
    adb -s "$serial" shell settings --user 0 put system "$key" "$original_setting"
  fi
  [[ "$(adb -s "$serial" shell settings --user 0 get system "$key" | tr -d '\r')" == "$original_setting" ]]
}
mouse_pid=""
trial_pid=""
cleanup() {
  local rc=$?
  trap - EXIT
  set +e
  if [[ -n "$trial_pid" ]]; then wait "$trial_pid" || rc=1; fi
  restore_setting || rc=1
  if [[ -n "$mouse_pid" ]]; then kill "$mouse_pid" 2>/dev/null; wait "$mouse_pid" 2>/dev/null; fi
  adb -s "$serial" shell rm -f /data/local/tmp/frro-mouse.json
  collect_logs
  exit "$rc"
}
trap cleanup EXIT
set_scale() {
  adb -s "$serial" shell settings --user 0 put system "$key" 2.0
  local actual
  actual="$(adb -s "$serial" shell settings --user 0 get system "$key" | tr -d '\r')"
  [[ "$actual" == 2.0 || "$actual" == 2 ]]
  sleep 3
}
refresh() {
  set_scale
  restore_setting
  sleep 3
  echo "REFRESH_SETTING_RESTORED=true" | tee -a frro-trial.log
}
diagnose() {
  local phase="$1"
  local out="frro-visual/resources-$phase.txt"
  if timeout 8 adb -s "$serial" shell cmd resources dump "$initial_pid" > "$out" 2>&1 && [[ -s "$out" ]] && ! grep -Eqi 'unknown process|dump failed|exception' "$out"; then
    echo "RESOURCE_DUMP_CAPTURED=$phase"
  else
    echo "RESOURCE_DUMP_UNAVAILABLE=$phase" | tee -a "$out"
  fi
  adb -s "$serial" logcat -d -t 3000 -s ActivityThread:I > "frro-visual/activitythread-$phase.txt" 2>&1 || true
}
framework_refresh() {
  local phase="$1"
  echo "APPINFO_REFRESH=$phase" | tee -a frro-trial.log
  timeout 15 adb -s "$serial" shell cmd activity update-appinfo 0 android | tee -a frro-trial.log
  sleep 4
  diagnose "$phase"
}
adb -s "$serial" shell am start -W -a android.settings.SETTINGS
sleep 3
adb -s "$serial" exec-out screencap -p > frro-visual/00-no-mouse.png
adb -s "$serial" shell command -v uinput
python3 - <<'PY'
import json
from pathlib import Path
registration = json.loads(Path('sandbox/pointer-vector/mouse-events.json').read_text().splitlines()[0])
events = [registration, {"id":1,"command":"delay","duration":3000}]
for i in range(650):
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
capture original
diagnose baseline
set_scale
capture control-scaled
restore_setting
sleep 3
capture control-restored
if ! python3 sandbox/pointer-lab/verify-d6-control.py frro-visual | tee frro-visual/control-result.txt; then
  echo "D6_INCONCLUSIVE=stock_scale_positive_control_failed" | tee -a frro-trial.log
  exit 1
fi
echo "D6_STOCK_SCALE_CONTROL_VERIFIED=true" | tee -a frro-trial.log
decode() {
  local phase="$1"
  local log="frro-visual/decode-$phase.txt"
  if timeout 15 adb -s "$serial" shell am instrument -w com.alroy.pointify.sandbox/.DecodeProbe > "$log" 2>&1 &&
      grep -Fq 'DECODE_PROBE_COMPLETE=true' "$log" && ! grep -Eq 'INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|PROBE_FAILURE=' "$log"; then
    echo "DECODE_PROBE_CAPTURED=$phase"
  else
    echo "DECODE_PROBE_UNAVAILABLE=$phase"
  fi
  cat "$log"
}
decode baseline
adb -s "$serial" shell "CLASSPATH='$apk' /system/bin/app_process /system/bin com.alroy.pointify.sandbox.EmulatorFrroTrial '$apk' control mdpi" | tee -a frro-trial.log
case "${D8_CONFIG:-}" in default|anydpi) ;; *) echo "Invalid D8_CONFIG"; exit 1;; esac
winner=""
for config in "${D8_CONFIG:?D8_CONFIG required}"; do
  for design in ring cross; do
    tag="$config-$design"
    phase_log="frro-visual/$tag.log"
    adb -s "$serial" shell "CLASSPATH='$apk' /system/bin/app_process /system/bin com.alroy.pointify.sandbox.EmulatorFrroTrial '$apk' '$design' '$config'" > "$phase_log" 2>&1 &
    trial_pid=$!
    opened=false
    for i in $(seq 1 20); do
      if grep -qx "VISUAL_WINDOW_OPEN=$design" "$phase_log"; then opened=true; break; fi
      if ! kill -0 "$trial_pid" 2>/dev/null; then break; fi
      sleep 1
    done
    if [[ "$opened" != true ]]; then
      cat "$phase_log" | tee -a frro-trial.log
      wait "$trial_pid" || true
      trial_pid=""
      if grep -qx 'REMOVED=true' "$phase_log" && grep -qx 'BASELINE_RESTORED=true' "$phase_log"; then
        echo "CASE_TRANSPORT_FAILED=$tag" | tee -a frro-trial.log
        break
      fi
      echo "CASE_ROLLBACK_UNVERIFIED=$tag"
      exit 1
    fi
    framework_refresh "active-$tag"
    refresh
    capture "$tag"
    kill -0 "$trial_pid"
    decode "$tag"
    kill -0 "$trial_pid"
    wait "$trial_pid" || { cat "$phase_log"; exit 1; }
    trial_pid=""
    cat "$phase_log" | tee -a frro-trial.log
    grep -qx 'REMOVED=true' "$phase_log"
    grep -qx 'BASELINE_RESTORED=true' "$phase_log"
    framework_refresh "removed-$tag"
    refresh
    capture "restored-$tag"
    [[ "$(adb -s "$serial" shell pidof system_server | tr -d '\r')" == "$initial_pid" ]]
    [[ "$(adb -s "$serial" shell getenforce | tr -d '\r')" == Enforcing ]]
    rc=0
    python3 sandbox/pointer-lab/verify-d78-case.py frro-visual "$tag" "$design" | tee "frro-visual/result-$tag.txt" || rc=$?
    if [[ "$rc" == 3 ]]; then
      # One complete repeat of the restoration measurement, never relax the threshold.
      mv "frro-visual/result-$tag.txt" "frro-visual/first-result-$tag.txt"
      for i in 1 2 3; do mv "frro-visual/restored-$tag-$i.png" "frro-visual/first-restored-$tag-$i.png"; done
      capture "restored-$tag"
      rc=0
      python3 sandbox/pointer-lab/verify-d78-case.py frro-visual "$tag" "$design" | tee "frro-visual/result-$tag.txt" || rc=$?
    fi
    if [[ "$rc" == 2 ]]; then
      echo "CASE_VISUAL_FAILED=$tag" | tee -a frro-trial.log
      break
    elif [[ "$rc" != 0 ]]; then
      echo "CASE_VISUAL_RESTORE_OR_MEASUREMENT_UNVERIFIED=$tag" | tee -a frro-trial.log
      exit 1
    fi
    echo "CASE_VISUAL_PASS=$tag" | tee -a frro-trial.log
    if [[ "$design" == cross ]]; then winner="$config"; fi
  done
  if [[ -n "$winner" ]]; then break; fi
done
decode restored
restore_setting
[[ "$(adb -s "$serial" shell pidof system_server | tr -d '\r')" == "$initial_pid" ]]
[[ "$(adb -s "$serial" shell getenforce | tr -d '\r')" == Enforcing ]]
if [[ -z "$winner" ]]; then
  echo "D78_NO_VISUAL_SUCCESS=true" | tee -a frro-trial.log
  exit 1
fi
echo "D78_VISUAL_APPLY_AND_RESTORE_VERIFIED=$winner" | tee -a frro-trial.log
