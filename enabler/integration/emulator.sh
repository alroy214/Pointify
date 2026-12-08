#!/usr/bin/env bash
set -euo pipefail
serial="${ANDROID_SERIAL:-}"
[[ "$serial" == emulator-* ]]
[[ "$(adb devices | awk 'NR>1 && $2=="device"{print $1}')" == "$serial" ]]
a() { adb -s "$serial" "$@"; }
prop() { a shell getprop "$1" | tr -d '\r'; }
[[ "$(prop ro.kernel.qemu)" == 1 ]]
[[ "$(prop ro.build.type)" == userdebug ]]
expected_api="${1:?API required}"
case "$expected_api" in 29|33|37) ;; *) exit 1 ;; esac
[[ "$(prop ro.build.version.sdk)" == "$expected_api" ]]
[[ "$(prop ro.product.cpu.abi)" == x86_64 ]]
if [[ "$expected_api" == 37 ]]; then [[ "$(prop ro.product.device)" == emu64xa16k ]]; fi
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
echo "PHASE=install-integration-apks"
pkg=com.alroy.pointify.enabler
cli() { a shell sh /data/adb/modules/zygisk_vector/cli "$@"; }
a install lab-runtime/debug-host.apk
a install lab-runtime/debug-test.apk
a install lab-runtime/debug-companion.apk
setup_ui() {
  local label="$1" expected="$2" refresh_text="${3:-Refresh diagnostics}"
  a shell am start -W -n "$pkg/.SetupActivity"
  local ok=false
  for attempt in $(seq 1 12); do
    a shell uiautomator dump /data/local/tmp/pointify-setup.xml >/dev/null
    a pull /data/local/tmp/pointify-setup.xml "integration-setup-$label.xml" >/dev/null
    if python3 - "integration-setup-$label.xml" "$expected" "$refresh_text" <<'PY'
import sys
import xml.etree.ElementTree as ET
nodes = list(ET.parse(sys.argv[1]).iter("node"))
assert any(n.get("text", "").startswith(sys.argv[2]) for n in nodes), [n.get("text") for n in nodes]
assert any(n.get("text", "").casefold() == sys.argv[3].casefold()
           and n.get("class") == "android.widget.Button"
           and n.get("enabled") == "true" for n in nodes), [(n.get("text"), n.get("enabled")) for n in nodes]
PY
    then ok=true; break; fi
    sleep 1
  done
  a exec-out screencap -p > "enabler-setup-$label.png"
  [[ "$ok" == true ]]
  a shell input keyevent KEYCODE_HOME
}
setup_ui inactive "System bridge not detected."
found=false
for i in $(seq 1 20); do
  if cli modules ls | grep -F "$pkg"; then found=true; break; fi
  sleep 2
done
[[ "$found" == true ]]
cli modules enable "$pkg"
cli scope set "$pkg" system/0 com.alroy.pointify/0
cli scope ls "$pkg" | tee "$tmp/scope.txt"
awk '$1 == "system" && $2 == "0" { systemFound=1 } $1 == "com.alroy.pointify" && $2 == "0" { appFound=1 } END { exit !(systemFound && appFound) }' "$tmp/scope.txt"
a logcat -G 16M
echo "PHASE=restart-with-enabler"
python3 "$tmp/Magisk/build.py" emulator "$tmp/magisk.apk"
wait_boot
pid="$(a shell pidof system_server | tr -d '\r')"
[[ -n "$pid" ]]
[[ "$(a shell getenforce | tr -d '\r')" == Enforcing ]]
for i in $(seq 1 25); do
  a logcat -d -s PointifyEnabler:V > "$tmp/bridge.log"
  if grep -q BRIDGE_PUBLISHED "$tmp/bridge.log"; then break; fi
  sleep 1
done
cat "$tmp/bridge.log"
grep -q BACKEND_HOOK_INSTALLED "$tmp/bridge.log"
grep -q BRIDGE_PUBLISHED "$tmp/bridge.log"
# A caller other than the signed main application must be refused.
a shell content call --uri content://com.alroy.pointify.enabler.bridge --method connect > "$tmp/unauthorized.txt" 2>&1 || true
cat "$tmp/unauthorized.txt"
grep -Eq 'SecurityException|Unauthorized bridge access|Permission Denial' "$tmp/unauthorized.txt"
echo "PHASE=pointify-instrumentation"
a shell am start -a android.settings.SETTINGS
if a shell command -v uinput; then
  a push enabler/integration/mouse-events.json /data/local/tmp/pointify-mouse-events.json
  a shell uinput /data/local/tmp/pointify-mouse-events.json > "$tmp/uinput.log" 2>&1 &
else
  a push enabler/integration/legacy-mouse /data/local/tmp/pointify-legacy-mouse
  a shell chmod 700 /data/local/tmp/pointify-legacy-mouse
  a shell /data/local/tmp/pointify-legacy-mouse > "$tmp/uinput.log" 2>&1 &
fi
mouse_pid=$!
sleep 4
a shell am instrument -w -r -e class 'com.alroy.pointify.EnablerIntegrationTest#existingEngineWorksWithActiveEnabler' com.alroy.pointify.test/androidx.test.runner.AndroidJUnitRunner | tee integration-test.txt
grep -q 'OK (1 test)' integration-test.txt
a logcat -d -s PointifyEnabler:V | tee integration-hook.txt
grep -q POINTIFY_HOOKS_INSTALLED integration-hook.txt
[[ "$(grep -c CURSOR_APPLIED integration-hook.txt)" -ge 2 ]]
grep -q CURSOR_RESTORED integration-hook.txt
if grep -Eq 'RELOAD_FAILED|BRIDGE_INIT_FAILED|POINTIFY_HOOKS_UNAVAILABLE' integration-hook.txt; then exit 1; fi
for name in original magenta cyan restored; do
  a pull "/data/user/0/com.alroy.pointify/cache/enabler-$name.png" "enabler-$name.png"
done
[[ "$(a shell pidof system_server | tr -d '\r')" == "$pid" ]]
[[ "$(prop sys.boot_completed)" == 1 ]]
[[ "$(a shell getenforce | tr -d '\r')" == Enforcing ]]
echo "INTEGRATION_SUBMISSION_VERIFIED=true"
echo "PHASE=provider-restart-regression"
instrument_case() {
  a shell am instrument -w -r -e class "com.alroy.pointify.EnablerIntegrationTest#$1" com.alroy.pointify.test/androidx.test.runner.AndroidJUnitRunner | tee "integration-$1.txt"
  grep -q 'OK (1 test)' "integration-$1.txt"
}
instrument_case leaveCustomPointerForRecovery
sleep 2
# Exact package process only; the script has already verified disposable emulator identity.
provider_pid="$(a shell pidof "$pkg" | tr -d '\r')"
[[ "$provider_pid" =~ ^[0-9]+$ ]]
[[ "$(a shell cat "/proc/$provider_pid/cmdline" | tr -d '\000\r')" == "$pkg" ]]
a logcat -c
a shell kill -9 "$provider_pid"
instrument_case providerLossRejectsHost
recovered=false
for attempt in $(seq 1 100); do
  a logcat -d -s PointifyEnabler:V > "$tmp/recovery.log"
  if grep -q BRIDGE_PROVIDER_REPLACED "$tmp/recovery.log" && grep -q BRIDGE_PUBLISHED "$tmp/recovery.log" && grep -q CURSOR_RESTORED_BRIDGE_LOST "$tmp/recovery.log"; then
    recovered=true
    break
  fi
  sleep 1
done
cat "$tmp/recovery.log" | tee integration-recovery.txt
[[ "$recovered" == true ]]
instrument_case providerRecoveryRestoresHost
[[ "$(a shell pidof system_server | tr -d '\r')" == "$pid" ]]
[[ "$(a shell getenforce | tr -d '\r')" == Enforcing ]]
echo "PROVIDER_RESTART_RECOVERY_VERIFIED=true"
setup_ui recovered "System endpoint published."
# Android 13 per-app locale, limited to the disposable companion.
a shell cmd locale set-app-locales "$pkg" --user 0 --locales he
setup_ui hebrew "זוהתה נקודת חיבור" "רענון אבחון"
a shell cmd locale set-app-locales "$pkg" --user 0 --locales en
instrument_case studioRequestsFromMainDispatchToRealBridge
[[ "$(a shell pidof system_server | tr -d '\r')" == "$pid" ]]
[[ "$(a shell getenforce | tr -d '\r')" == Enforcing ]]
echo "SETUP_UI_AND_REAL_HOST_DISPATCH_VERIFIED=true"
kill "$mouse_pid" 2>/dev/null || true
echo "PHASE=release-signed-runtime"
a uninstall com.alroy.pointify.test
# Upgrade both packages to the actual non-debuggable candidates with the same disposable signer.
a install -r lab-runtime/host.apk
a install -r lab-runtime/companion.apk
a install lab-runtime/release-probe.apk
a logcat -c
python3 "$tmp/Magisk/build.py" emulator "$tmp/magisk.apk"
wait_boot
release_pid="$(a shell pidof system_server | tr -d '\r')"
[[ -n "$release_pid" ]]
for attempt in $(seq 1 50); do
  a logcat -d -s PointifyEnabler:V > "$tmp/release-bridge.log"
  if grep -q BRIDGE_PUBLISHED "$tmp/release-bridge.log"; then break; fi
  sleep 1
done
grep -q BRIDGE_PUBLISHED "$tmp/release-bridge.log"
release_case() {
  a shell am instrument -w -r -e probe "$1" com.alroy.pointify.releaseprobe/.ReleaseProbe | tee "integration-release-$1.txt"
  grep -Fq "INSTRUMENTATION_RESULT: release_probe=PASS:$1" "integration-release-$1.txt"
  grep -Fq "INSTRUMENTATION_CODE: -1" "integration-release-$1.txt"
}
release_case signedReleaseHostAndProtocol
a logcat -d -s PointifyEnabler:V | tee integration-release-hook.txt
grep -q POINTIFY_HOOKS_INSTALLED integration-release-hook.txt
grep -q CURSOR_APPLIED integration-release-hook.txt
grep -q CURSOR_RESTORED integration-release-hook.txt
[[ "$(a shell pidof system_server | tr -d '\r')" == "$release_pid" ]]
[[ "$(a shell getenforce | tr -d '\r')" == Enforcing ]]
echo "SIGNED_RELEASE_POSITIVE_AND_PROTOCOL_VERIFIED=true"
# A differently signed exact-package host must be refused. This is a disposable emulator only.
a uninstall com.alroy.pointify.releaseprobe
a uninstall com.alroy.pointify
a install lab-runtime/wrong-host.apk
a install lab-runtime/wrong-test.apk
release_case wrongSignerCannotConnect
[[ "$(a shell pidof system_server | tr -d '\r')" == "$release_pid" ]]
[[ "$(a shell getenforce | tr -d '\r')" == Enforcing ]]
echo "SIGNED_RELEASE_WRONG_SIGNER_REJECTED=true"
cli modules disable "$pkg"
