#!/usr/bin/env bash
set -euo pipefail
serial="${ANDROID_SERIAL:-}"
[[ "$serial" == emulator-* ]] || { echo "Disposable emulator required"; exit 1; }
adb -s "$serial" shell getprop ro.kernel.qemu | grep -q '^1'
adb -s "$serial" shell getprop ro.build.type | grep -Eq '^(userdebug|eng)'
adb -s "$serial" root
adb -s "$serial" wait-for-device
adb -s "$serial" shell id -u | tr -d '\r' | grep -qx 0
adb -s "$serial" shell wm density | tr -d '\r' | tee /tmp/pointify-lab-density
 grep -qx "Physical density: 160" /tmp/pointify-lab-density
if grep -q "Override density:" /tmp/pointify-lab-density; then echo "Unexpected density override"; exit 1; fi
adb -s "$serial" install sandbox/pointer-lab/app/build/outputs/apk/debug/app-debug.apk
apk="$(adb -s "$serial" shell pm path com.alroy.pointify.sandbox | tr -d '\r' | sed -n 's/^package://p' | head -1)"
[[ "$apk" =~ ^/data/app/[a-zA-Z0-9_./=~+-]+/base\.apk$ ]]
trap 'adb -s "$serial" logcat -d -t 500 -s AndroidRuntime:E OverlayManager:V OverlayManagerService:V idmap2:V 2>&1 | tee -a frro-trial.log || true' EXIT
adb -s "$serial" shell "CLASSPATH='$apk' /system/bin/app_process /system/bin com.alroy.pointify.sandbox.EmulatorFrroTrial" | tee frro-trial.log
grep -qx 'REMOVED=true' frro-trial.log
grep -qx 'BASELINE_RESTORED=true' frro-trial.log
