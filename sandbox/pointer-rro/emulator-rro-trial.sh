#!/usr/bin/env bash
set -euo pipefail
serial="${ANDROID_SERIAL:-}"
[[ "$serial" == emulator-* ]] || { echo "Disposable emulator required"; exit 1; }
[[ "$(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
adb -s "$serial" shell getprop ro.build.type | grep -Eq '^(userdebug|eng)'
adb -s "$serial" root
adb -s "$serial" wait-for-device
[[ "$(adb -s "$serial" shell id -u | tr -d '\r')" == 0 ]]
trap 'adb -s "$serial" logcat -d -t 1500 -s OverlayManager:V OverlayManagerService:V idmap2:V idmap2d:V 2>&1 | tee -a rro-trial.log || true' EXIT
python3 -u sandbox/pointer-rro/sandbox.py --serial "$serial" experiment --noninteractive 2>&1 | tee rro-trial.log
grep -qx 'LOOKUP_CHANGED=true' rro-trial.log
grep -qx 'REMOVED=true' rro-trial.log
grep -qx 'BASELINE_RESTORED=true' rro-trial.log
