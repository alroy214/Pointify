#!/usr/bin/env bash
# Test the actual deliverable APKs, not a fake NanoProvider or debug-only instrumentation.
set -euo pipefail
pkg=com.alroy.pointify.nanosandbox
activity="$pkg/.SandboxActivity"
mkdir -p nano-runtime-results
adb shell input keyevent 82
for variant in debug optimized; do
  apk="nano-artifact/Pointify-Nano-Sandbox-$variant.apk"
  echo "Testing real SDK startup: $variant"
  adb install -r "$apk"
  adb shell am force-stop "$pkg"
  adb logcat -c
  adb shell am start -W -n "$activity" | tee "nano-runtime-results/$variant-launch.txt"
  passed=false
  deadline=$((SECONDS + 60))
  while (( SECONDS < deadline )); do
    if timeout 12s adb shell uiautomator dump /sdcard/nano-smoke.xml >/dev/null 2>&1 &&
       timeout 5s adb shell cat /sdcard/nano-smoke.xml > "nano-runtime-results/$variant-ui.xml"; then
      result=$(python3 - "nano-runtime-results/$variant-ui.xml" <<'PY'
import sys, xml.etree.ElementTree as ET
try:
    root = ET.parse(sys.argv[1]).getroot()
except ET.ParseError:
    print("pending")
    sys.exit(0)
texts = [node.get("text", "") for node in root.iter("node")
         if node.get("package") == "com.alroy.pointify.nanosandbox"]
if any(t.startswith("Nano request failed.") for t in texts):
    print("failed")
elif any(t.startswith(("Ready · ", "☹ Gemini Nano is unavailable",
                      "Model download required.", "Model downloading…", "Downloaded "))
         for t in texts):
    print("passed")
else:
    print("pending")
PY
)
      if [[ "$result" == passed ]]; then passed=true; break; fi
      if [[ "$result" == failed ]]; then break; fi
    fi
    sleep 1
  done
  adb logcat -d -b crash > "nano-runtime-results/$variant-crash.txt"
  adb logcat -d -v raw -s PointifyNanoInit:E > "nano-runtime-results/$variant-init-stack.txt"
  if [[ "$passed" != true ]]; then
    echo "::error::$variant failed real Nano startup/status smoke test"
    cat "nano-runtime-results/$variant-init-stack.txt"
    cat "nano-runtime-results/$variant-ui.xml" 2>/dev/null || true
    exit 1
  fi
  echo "$variant: real SDK startup/status passed"
done
echo "Both exact candidate APKs passed startup/status; debug-to-optimized update succeeded on emulator." >> "$GITHUB_STEP_SUMMARY"
echo "Emulator does not verify Gemini Nano inference, model download, permanent signature or physical-device behavior." >> "$GITHUB_STEP_SUMMARY"
