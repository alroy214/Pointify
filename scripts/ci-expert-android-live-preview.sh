#!/usr/bin/env bash
# Fails closed; no local fixture, token override, or provider fault switch.
set -euo pipefail
app=com.alroy.pointify.preview
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
test_class=com.alroy.pointify.ExpertRecipeLivePreviewTest
credential_path=files/expert-live-preview-account.json

# Unexport before any child starts. Keep the credential in a shell local and
# transfer only over stdin to the disposable APK's private directory.
account="${POINTIFY_LIVE_PREVIEW_ACCOUNT:-}"
unset POINTIFY_LIVE_PREVIEW_ACCOUNT
if [[ -z "$account" || ${#account} -gt 4096 ]]; then
    echo 'Missing or invalid scoped synthetic Preview account' >&2
    exit 1
fi
uid="${POINTIFY_LIVE_ACCEPTANCE_UID:-}"
unset POINTIFY_LIVE_ACCEPTANCE_UID
if [[ ! "$uid" =~ ^[A-Za-z0-9_-]{8,128}$ ]]; then
    echo 'Missing or invalid pinned synthetic Preview UID' >&2
    exit 1
fi
expected="${POINTIFY_LIVE_EXPECTED_ROUTE:-}"
unset POINTIFY_LIVE_EXPECTED_ROUTE
case "$expected" in
    primary|backup|failover) ;;
    *) echo 'Missing or invalid expected route assertion' >&2; exit 1 ;;
esac
canary="${POINTIFY_LIVE_PROOF_CANARY_JOB:-}"
unset POINTIFY_LIVE_PROOF_CANARY_JOB
if [[ ! "$canary" =~ ^[a-f0-9]{64}$ ]]; then
    echo 'Missing or invalid previous synthetic receipt for verifier preflight' >&2
    exit 1
fi
config="$RUNNER_TEMP/pointify-live-preview-firebase/pointify-community-preview.json"
# Warm the approved ingress before creating a receipt. This is only service
# reachability; the Android test below provides the end-to-end evidence.
curl --proto '=https' --max-time 90 --fail --silent --show-error -o /dev/null \
    https://pointify-expert-preview-backup.onrender.com/healthz
# Do not create a new live receipt when route evidence cannot be verified.
printf '%s' "$account" | python3 scripts/check-expert-live-provider-proof.py --preflight "$uid" "$config" "$canary"
unset canary

cleanup() {
    adb shell -T "run-as $app rm -f $credential_path" >/dev/null 2>&1 || true
    adb shell pm clear "$app" >/dev/null 2>&1 || true
}
trap cleanup EXIT
adb install -t app/build/outputs/apk/debug/app-debug.apk
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm list instrumentation | tr -d '\r' | \
    grep -Fx "instrumentation:$runner (target=$app)"
printf '%s' "$account" | adb shell -T \
    "run-as $app sh -c 'umask 077; mkdir -p files; cat > $credential_path'"
report="$(mktemp)"
trap 'rm -f "$report"; cleanup' EXIT
if ! timeout 480s adb shell am instrument -w -r -e class "$test_class" -e pointifyLivePreview true \
    -e pointifyLivePreviewUid "$uid" "$runner" >"$report" 2>&1; then
    echo 'Live Preview Android runner transport failed or timed out' >&2
    exit 1
fi
python3 - "$report" "$test_class" <<'PY'
import importlib.util
import pathlib
import sys

spec = importlib.util.spec_from_file_location("ci_instrumentation", "scripts/ci-instrumentation.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
cases, errors = module.parse_report(pathlib.Path(sys.argv[1]).read_text())
expected = (sys.argv[2], "newOwnerRecipePublishesExactReviewedGifToGuest")
if errors or cases != {expected: 0}:
    # Raw reports could include a private job path in an exception URL.
    import re
    category = re.search(r"^INSTRUMENTATION_STATUS: stack=([A-Za-z0-9_.$]+)", pathlib.Path(sys.argv[1]).read_text(), re.M)
    raise SystemExit("Live Preview instrumentation failed" + (f": {category[1]}" if category else ""))
PY
# Never print private job IDs. Hand their evidence and the same scoped
# account to a separate verifier on stdin, not argv, env or artifacts.
proof="$(adb shell -T "run-as $app cat files/expert-live-preview-proof.json")"
printf '%s\0%s' "$account" "$proof" | python3 scripts/check-expert-live-provider-proof.py \
    "$expected" "$uid" "$config"
unset proof account
