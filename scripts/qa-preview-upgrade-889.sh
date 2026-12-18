pkg=com.alroy.pointify.preview
adb shell svc wifi disable
adb shell svc data disable
launch() {
  local build="$1"
  local aapt launchable
  aapt=$(find "$ANDROID_HOME/build-tools" -name aapt | sort -V | tail -1)
  launchable=$("$aapt" dump badging "$RUNNER_TEMP/preview-$build.apk" | awk -F "'" '/^launchable-activity: name=/ {print $2}')
  test -n "$launchable"
  adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$pkg/$launchable" | tee "$RUNNER_TEMP/preview-launch.txt"
  grep -q 'Status: ok' "$RUNNER_TEMP/preview-launch.txt"
  adb shell pidof "$pkg" | grep -Eq '[0-9]+'
}
state() {
  adb shell dumpsys package "$pkg" | tr -d '\r'
}
adb install "$RUNNER_TEMP/preview-848.apk"
state | grep 'versionCode=100848'
launch 848
before=$(state | awk '/firstInstallTime=/ && !seen++')
adb install -r "$RUNNER_TEMP/preview-889.apk"
state | grep 'versionCode=100889'
after=$(state | awk '/firstInstallTime=/ && !seen++')
test -n "$before" && test "$before" = "$after"
launch 889
echo 'PASS: verified signed APKs installed in place and launched; first-install timestamp unchanged.'
