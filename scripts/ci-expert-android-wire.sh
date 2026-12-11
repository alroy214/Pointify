#!/usr/bin/env bash
# Uses Android Emulator's host loopback bridge; no test contacts a live provider.
set -euo pipefail
repo="$(pwd)"
work="${RUNNER_TEMP:?}/pointify-expert-android"
publisher="$repo/prototypes/expert-community-publisher"
mkdir -p "$work" test-results/expert-android-wire

java -jar "$work/firestore.jar" --host 127.0.0.1 --port 19135 > "$work/firestore.log" 2>&1 &
firestore_pid=$!
bridge_pid=
wire_pid=
cleanup() {
    if [[ -n "$bridge_pid" ]]; then sudo -n kill "$bridge_pid" 2>/dev/null || true; fi
    if [[ -n "$wire_pid" ]]; then kill "$wire_pid" 2>/dev/null || true; fi
    kill "$firestore_pid" 2>/dev/null || true
}
trap cleanup EXIT
for i in {1..30}; do
    if curl -sS -o /dev/null 'http://127.0.0.1:19135/' 2>/dev/null; then break; fi
    if [[ "$i" == 30 ]]; then cat "$work/firestore.log"; exit 1; fi
    sleep 1
done

umask 077
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj '/CN=Pointify isolated Android fixture' \
    -addext 'subjectAltName=IP:10.0.2.2,IP:127.0.0.1' \
    -addext 'extendedKeyUsage=serverAuth' \
    -keyout "$work/fixture.key" -out "$work/fixture.crt" 2>"$work/tls.log"
cert="$(openssl x509 -in "$work/fixture.crt" -outform DER | base64 -w0)"
export PYTHONPATH="$publisher:$publisher/recipe-v2"
python "$publisher/recipe-v2/android_wire_fixture.py" --firestore-port 19135 \
    --assets "$work/verified_assets" --native "$work/pointify-mp1.so" \
    --tls-cert "$work/fixture.crt" --tls-key "$work/fixture.key" --https-port 18443 \
    >"$work/fixture.log" 2>&1 &
wire_pid=$!
# Bind only runner localhost on HTTPS's default port, then drop user/group
# privileges immediately. The application and its TLS code never run as root.
sudo -n socat TCP4-LISTEN:443,bind=127.0.0.1,reuseaddr,fork,su-d="$(id -un)" \
    TCP4:127.0.0.1:18443 >"$work/bridge.log" 2>&1 &
bridge_pid=$!
for i in {1..40}; do
    if curl -fsS --cacert "$work/fixture.crt" 'https://127.0.0.1/healthz' >/dev/null 2>&1; then break; fi
    if [[ "$i" == 40 ]]; then cat "$work/fixture.log" "$work/bridge.log"; exit 1; fi
    sleep 1
done

adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
runner=com.alroy.pointify.preview.test/androidx.test.runner.AndroidJUnitRunner
adb shell pm list instrumentation | tr -d '\r' | \
    grep -Fx "instrumentation:$runner (target=com.alroy.pointify.preview)"
test_class=com.alroy.pointify.ExpertRecipePublicationWireTest
timeout_test=com.alroy.pointify.designer.ExpertRasterTest
gif_test=com.alroy.pointify.designer.ExpertGifPanelTest
report=test-results/expert-android-wire/instrumentation.txt
adb shell am instrument -w -r -e class "$test_class,$timeout_test#timedOutGenerationReturnsFailureAndAllowsRetry,$timeout_test#invalidPngNeverBecomesDraftAndNextValidPngWorks,$timeout_test#activeGenerationIsExclusiveAndParentCancellationReleasesIt,$gif_test#supportedPreviewOnlyCallsInjectedTrialOnExplicitTry" -e pointifyExpertWire true \
    -e fixtureCertificate "$cert" "$runner" \
    | tee "$report"
python - "$report" "$test_class" "$timeout_test" "$gif_test" <<'PY'
import importlib.util
import pathlib
import sys

spec = importlib.util.spec_from_file_location("ci_instrumentation", "scripts/ci-instrumentation.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
cases, errors = module.parse_report(pathlib.Path(sys.argv[1]).read_text())
expected = (sys.argv[2], "ownerReviewsAndPublishesThenGuestReadsExactGif")
timeout = (sys.argv[3], "timedOutGenerationReturnsFailureAndAllowsRetry")
gif = (sys.argv[4], "supportedPreviewOnlyCallsInjectedTrialOnExplicitTry")
invalid = (sys.argv[3], "invalidPngNeverBecomesDraftAndNextValidPngWorks")
cancelled = (sys.argv[3], "activeGenerationIsExclusiveAndParentCancellationReleasesIt")
if errors or cases != {expected: 0, timeout: 0, invalid: 0, cancelled: 0, gif: 0}:
    raise SystemExit(f"Android wire test did not pass: {errors!r}; {cases!r}")
PY
