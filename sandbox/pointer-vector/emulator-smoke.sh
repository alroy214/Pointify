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
a root
a wait-for-device
[[ "$(a shell id -u | tr -d '\r')" == 0 ]]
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
echo "Review Vector status and injection logs: this does not prove a Pointify hook executed."
