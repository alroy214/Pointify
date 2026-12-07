#!/usr/bin/env bash
set -euo pipefail
serial="${ANDROID_SERIAL:-}"
[[ "$serial" == emulator-* ]]
[[ "$(adb devices | awk 'NR>1 && $2=="device"{print $1}')" == "$serial" ]]
a() { adb -s "$serial" "$@"; }
prop() { a shell getprop "$1" | tr -d '\r'; }
[[ "$(prop ro.kernel.qemu)" == 1 ]]
[[ "$(prop ro.build.type)" == userdebug ]]
[[ "$(prop ro.build.version.sdk)" == 36 ]]
[[ "$(prop ro.product.cpu.abi)" == x86_64 ]]
echo "PHASE=adb-root-readiness"
root_ready=false
for attempt in $(seq 1 6); do
  echo "ROOT_ATTEMPT=$attempt"
  if timeout 20 adb -s "$serial" wait-for-device && a root; then
    if timeout 20 adb -s "$serial" wait-for-device && [[ "$(a shell id -u | tr -d '\r')" == 0 ]]; then
      root_ready=true
      break
    fi
  fi
  sleep 3
done
if [[ "$root_ready" != true ]]; then
  a shell getprop ro.build.fingerprint || true
  adb devices -l
  echo "ROOT_READINESS_FAILED"
  exit 1
fi
echo "ROOT_READY=true"
[[ "$(a shell getenforce | tr -d '\r')" == Enforcing ]]
export ANDROID_SERIAL="$serial"
tmp="$(mktemp -d)"
collect() {
  echo "=== diagnostics ==="
  a shell getenforce || true
  a shell ps -A | grep -Ei 'zygote|system_server|magisk|vector' || true
  a logcat -b crash -d -t 200 || true
  a logcat -d -t 4000 | grep -Ei 'Vector|LSPosed|Magisk|Zygisk|system_server.*died' | tail -200 || true
  rm -rf "$tmp"
}
trap collect EXIT
wait_boot() {
  for i in $(seq 1 90); do
    if [[ "$(prop sys.boot_completed 2>/dev/null || true)" == 1 ]] && a shell cmd package list packages android >/dev/null 2>&1; then return 0; fi
    sleep 2
  done
  echo "BOOT_TIMEOUT"
  return 1
}
download() {
  curl --fail --location --retry 2 --max-time 120 --output "$2" "$1"
  printf '%s  %s\n' "$3" "$2" | sha256sum -c -
}
echo "PHASE=fetch-pinned-official-releases"
download https://github.com/topjohnwu/Magisk/releases/download/v31.1/Magisk-v31.1.apk "$tmp/magisk.apk" 89cefac0a318afa39fb3880c45c87b036c05bc1ebf02a7a715b7f8d7c26ac6e7
download https://github.com/JingMatrix/Vector/releases/download/v2.2/Vector-v2.2-3080-Debug.zip "$tmp/vector.zip" d0c1bf2ca0f1b32e80eb1979e86316656137ac74dff9fe7d25ab624c83715ad7
git clone --depth 1 --branch v31.1 https://github.com/topjohnwu/Magisk.git "$tmp/Magisk"
echo "PHASE=official-temporary-magisk"
python3 "$tmp/Magisk/build.py" emulator "$tmp/magisk.apk"
wait_boot
a shell /data/adb/magisk/magisk -v
echo "PHASE=install-vector"
a push "$tmp/vector.zip" /data/local/tmp/pointify-vector.zip
a shell /data/adb/magisk/magisk --install-module /data/local/tmp/pointify-vector.zip
a shell "/data/adb/magisk/magisk --sqlite \"INSERT OR REPLACE INTO settings (key,value) VALUES ('zygisk',1);\""
a shell "/data/adb/magisk/magisk --sqlite \"SELECT value FROM settings WHERE key='zygisk';\"" | tr -d '\r' | tee "$tmp/zygisk-setting.txt"
grep -Eq '(^|[| ])value=1($|[| ])' "$tmp/zygisk-setting.txt"
echo "PHASE=restart-temporary-runtime"
python3 "$tmp/Magisk/build.py" emulator "$tmp/magisk.apk"
wait_boot
[[ "$(a shell getenforce | tr -d '\r')" == Enforcing ]]
echo "PHASE=vector-status"
a shell sh /data/adb/modules/zygisk_vector/cli status | tee "$tmp/vector-status.txt"
first="$(a shell pidof system_server | tr -d '\r')"
[[ -n "$first" ]]
sleep 20
[[ "$(a shell pidof system_server | tr -d '\r')" == "$first" ]]
[[ "$(prop sys.boot_completed)" == 1 ]]
echo "SYSTEM_SERVER_STABLE_20S=true"
echo "STATUS_QUERY_RETURNED=true"
echo "PHASE=install-pointify-read-only-module"
pkg=com.alroy.pointify.vectorlab
cli() { a shell sh /data/adb/modules/zygisk_vector/cli "$@"; }
a install sandbox/pointer-vector/app/build/outputs/apk/debug/app-debug.apk
found=false
for i in $(seq 1 20); do
  if cli modules ls | grep -F "$pkg"; then found=true; break; fi
  sleep 2
done
[[ "$found" == true ]]
cli modules enable "$pkg"
cli scope set "$pkg" system/0
cli scope ls "$pkg" | tee "$tmp/scope.txt"
grep -Eq '^system[[:space:]]+0[[:space:]]*
cli modules ls -e
cli status
a logcat -G 16M
a logcat -g
echo "PHASE=restart-with-module"
python3 "$tmp/Magisk/build.py" emulator "$tmp/magisk.apk"
wait_boot
[[ "$(a shell getenforce | tr -d '\r')" == Enforcing ]]
pid="$(a shell pidof system_server | tr -d '\r')"
echo "SYSTEM_SERVER_PID_BEFORE=$pid"
[[ -n "$pid" ]]
echo "DEVICE=$(prop ro.product.device) TYPE=$(prop ro.build.type) SDK=$(prop ro.build.version.sdk)"
cli status
cli modules ls -e
cli scope ls "$pkg"
a logcat -d -s PointifyVectorLab:V | tee "$tmp/early-hook.log"
a logcat -d | grep -Ei 'vectorlab|ProbeModule|SystemServerStarting|system.server.*(inject|module)|Vector.*(load.*module|system.server)' | tail -120 || true
a shell am start -a android.settings.SETTINGS
a shell input mouse motionevent MOVE 100 100 || true
a shell input mouse motionevent MOVE 150 150 || true
sleep 20
after="$(a shell pidof system_server | tr -d '\r')"
echo "SYSTEM_SERVER_PID_AFTER=$after"
a logcat -d -s PointifyVectorLab:V | tee "$tmp/hook.log"
cat "$tmp/early-hook.log" >> "$tmp/hook.log"
if ! grep -q "HOOK_INSTALLED" "$tmp/hook.log"; then
  echo "HOOK_REGISTRATION_NOT_OBSERVED"
  cli log cat | grep -Ei 'vectorlab|ProbeModule|system.server|exception' | tail -120 || true
fi
[[ "$after" == "$pid" ]]
echo "MODULE_SYSTEM_SERVER_STABLE_20S=true"
grep -q "HOOK_INSTALLED" "$tmp/hook.log"
if grep -q "HOOK_INVOKED" "$tmp/hook.log"; then echo "HOOK_CALLBACK_OBSERVED=true"; else echo "HOOK_CALLBACK_OBSERVED=false"; fi
echo "HOOK_REGISTRATION_VERIFIED=true"
cli modules disable "$pkg"
echo "Module disabled for future loads; disposable emulator will be destroyed."
 "$tmp/scope.txt"
cli modules ls -e
cli status
a logcat -G 16M
a logcat -g
echo "PHASE=restart-with-module"
python3 "$tmp/Magisk/build.py" emulator "$tmp/magisk.apk"
wait_boot
[[ "$(a shell getenforce | tr -d '\r')" == Enforcing ]]
pid="$(a shell pidof system_server | tr -d '\r')"
echo "SYSTEM_SERVER_PID_BEFORE=$pid"
[[ -n "$pid" ]]
echo "DEVICE=$(prop ro.product.device) TYPE=$(prop ro.build.type) SDK=$(prop ro.build.version.sdk)"
cli status
cli modules ls -e
cli scope ls "$pkg" | tee "$tmp/scope.txt"
grep -Eq '^system[[:space:]]+0[[:space:]]*
a logcat -d -s PointifyVectorLab:V | tee "$tmp/early-hook.log"
a logcat -d | grep -Ei 'vectorlab|ProbeModule|SystemServerStarting|system.server.*(inject|module)|Vector.*(load.*module|system.server)' | tail -120 || true
a shell am start -a android.settings.SETTINGS
a shell input mouse motionevent MOVE 100 100 || true
a shell input mouse motionevent MOVE 150 150 || true
sleep 20
after="$(a shell pidof system_server | tr -d '\r')"
echo "SYSTEM_SERVER_PID_AFTER=$after"
a logcat -d -s PointifyVectorLab:V | tee "$tmp/hook.log"
cat "$tmp/early-hook.log" >> "$tmp/hook.log"
if ! grep -q "HOOK_INSTALLED" "$tmp/hook.log"; then
  echo "HOOK_REGISTRATION_NOT_OBSERVED"
  cli log cat | grep -Ei 'vectorlab|ProbeModule|system.server|exception' | tail -120 || true
fi
[[ "$after" == "$pid" ]]
echo "MODULE_SYSTEM_SERVER_STABLE_20S=true"
grep -q "HOOK_INSTALLED" "$tmp/hook.log"
if grep -q "HOOK_INVOKED" "$tmp/hook.log"; then echo "HOOK_CALLBACK_OBSERVED=true"; else echo "HOOK_CALLBACK_OBSERVED=false"; fi
echo "HOOK_REGISTRATION_VERIFIED=true"
cli modules disable "$pkg"
echo "Module disabled for future loads; disposable emulator will be destroyed."
 "$tmp/scope.txt"
a logcat -d -s PointifyVectorLab:V | tee "$tmp/early-hook.log"
a logcat -d | grep -Ei 'vectorlab|ProbeModule|SystemServerStarting|system.server.*(inject|module)|Vector.*(load.*module|system.server)' | tail -120 || true
a shell am start -a android.settings.SETTINGS
a shell input mouse motionevent MOVE 100 100 || true
a shell input mouse motionevent MOVE 150 150 || true
sleep 20
after="$(a shell pidof system_server | tr -d '\r')"
echo "SYSTEM_SERVER_PID_AFTER=$after"
a logcat -d -s PointifyVectorLab:V | tee "$tmp/hook.log"
cat "$tmp/early-hook.log" >> "$tmp/hook.log"
if ! grep -q "HOOK_INSTALLED" "$tmp/hook.log"; then
  echo "HOOK_REGISTRATION_NOT_OBSERVED"
  cli log cat | grep -Ei 'vectorlab|ProbeModule|system.server|exception' | tail -120 || true
fi
[[ "$after" == "$pid" ]]
echo "MODULE_SYSTEM_SERVER_STABLE_20S=true"
grep -q "HOOK_INSTALLED" "$tmp/hook.log"
if grep -q "HOOK_INVOKED" "$tmp/hook.log"; then echo "HOOK_CALLBACK_OBSERVED=true"; else echo "HOOK_CALLBACK_OBSERVED=false"; fi
echo "HOOK_REGISTRATION_VERIFIED=true"
cli modules disable "$pkg"
echo "Module disabled for future loads; disposable emulator will be destroyed."
