#!/usr/bin/env bash
# Run the complete phone suite, tablet navigation suite and optimized
# Preview smoke against a disposable CI emulator.
set -euo pipefail
api="$1"

gradle_suite() {
    local layout="$1"
    shift
    local result=0
    mkdir -p "test-results/$layout"
    gradle :app:connectedDebugAndroidTest "$@" || result=$?
    local reports=app/build/outputs/androidTest-results/connected
    if [[ -d "$reports" ]]; then
        cp -r "$reports/." "test-results/$layout/"
    fi
    if (( result != 0 )); then
        adb logcat -d -s AndroidRuntime:E > "test-results/$layout/runtime.log" || true
        return "$result"
    fi
    # A successful task without instrumentation reports is not a pass.
    if ! find "test-results/$layout" -name 'TEST-*.xml' -print -quit | grep -q .; then
        echo "::error::Gradle instrumentation reports missing for $layout"
        return 1
    fi
}

adb shell wm size 1080x2400
adb shell wm density 360
if [[ "$api" == 31 ]]; then
    gradle_suite phone
else
    adb install -r -t ci-apks/app-debug.apk
    adb install -r -t ci-apks/app-debug-androidTest.apk
    python3 scripts/ci-instrumentation.py phone
fi

adb shell wm size 1920x1200
adb shell wm density 240
if [[ "$api" == 31 ]]; then
    gradle_suite tablet -Pandroid.testInstrumentationRunnerArguments.class=com.alroy.pointify.StudioNavigationTest
else
    adb shell pm clear com.alroy.pointify
    adb shell pm clear com.alroy.pointify.test
    python3 scripts/ci-instrumentation.py tablet
fi

adb shell wm size 1080x2400
adb shell wm density 360
adb install -r ci-apks/ordinary-preview-release.apk
python3 scripts/release-smoke.py

# Reuse one existing runner, and keep the ordinary Preview smoke first.
# The optional APK uses the same package as ordinary Preview: replace it
# only on the disposable emulator, never on an owner's device.
if [[ "$api" == 35 ]]; then
    test -s ci-apks/community-debug.apk
    test -s ci-apks/community-debug-androidTest.apk
    test -s ci-apks/community-release.apk
    adb uninstall com.alroy.pointify.preview
    adb install -r -t ci-apks/community-debug.apk
    adb install -r -t ci-apks/community-debug-androidTest.apk
    python3 scripts/ci-instrumentation.py community
    adb uninstall com.alroy.pointify.preview
    adb install -r ci-apks/preview-release.apk
    python3 scripts/release-smoke.py --community
fi
