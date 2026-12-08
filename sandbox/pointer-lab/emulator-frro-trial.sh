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
adb -s "$serial" shell ls -lZ "$apk" | tee /tmp/frro-apk-label.txt
adb -s "$serial" shell "CLASSPATH='$apk' /system/bin/app_process /system/bin com.alroy.pointify.sandbox.EmulatorFrroTrial '$apk'" | tee frro-trial.log
grep -qx 'SCALAR_REGISTERED=true' frro-trial.log
grep -qx 'INSTALLED_ASSET_READY=ring' frro-trial.log
grep -qx 'INSTALLED_ASSET_READY=cross' frro-trial.log
[[ "$(grep -cx 'LOOKUP_CHANGED=true' frro-trial.log)" == 2 ]]
[[ "$(grep -cx 'REMOVED=true' frro-trial.log)" == 3 ]]
[[ "$(grep -cx 'BASELINE_RESTORED=true' frro-trial.log)" == 3 ]]

[[ "$(adb -s "$serial" shell pidof system_server | tr -d '\r')" == "$initial_pid" ]]
[[ "$(adb -s "$serial" shell getenforce | tr -d '\r')" == Enforcing ]]
echo "FRRO_INSTALLED_ASSET_LOOKUP_AND_ROLLBACK_VERIFIED=true" | tee -a frro-trial.log
