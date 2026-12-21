#!/usr/bin/env bash
set -eu -o pipefail
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
apk="$tmp/Pointify.0.2.34.Preview.1403.apk"
fail() { echo "FAILED: $1" >&2; exit 1; }
echo 'Phase: official APK download'
curl --proto '=https' --proto-redir '=https' -fsSL --max-time 120 -o "$apk" 'https://github.com/alroy214/Pointify/releases/download/pointify-pr-587-50811752281-2/Pointify.0.2.34.Preview.1403.apk' || fail download
printf '%s  %s\n' b5c4f71edbb5ebbd0cd9d77239432adf0c197145c79b710f714b6667338f5e8f "$apk" | sha256sum --check --status || fail apk-sha256
echo 'Phase: exact APK hash verified; Android signature verification'
build_tools=$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)
if ! "$build_tools/apksigner" verify --print-certs "$apk" >"$tmp/cert.out"; then
    fail android-signature
fi
echo 'Android signature verified'
# The exact official APK digest already pins the signed file. Certificate
# comparison is reported independently rather than treating old labels or
# an output-style change as proof of an invalid signature.
if grep -Ei '^Signer #[0-9]+ certificate SHA[- ]?256([^:]*):' "$tmp/cert.out"; then
    if grep -Eiq '^Signer #[0-9]+ certificate SHA[- ]?256([^:]*):[[:space:]]*5ed9ec9592fec30042bae9b576120d7052b0acdf487f5d33d40b97830fe440fa[[:space:]]*$' "$tmp/cert.out"; then
        echo 'Signer matches independently recorded Preview certificate.'
    else
        echo 'Signer does not match independently recorded Preview certificate.'
    fi
else
    echo 'Signer comparison unavailable in this apksigner output format.'
fi
echo 'Phase: Android package and internal version code'
package=com.alroy.pointify.preview
"$build_tools/aapt" dump badging "$apk" >"$tmp/manifest.out" || fail manifest
head -1 "$tmp/manifest.out"
grep -E "^package: name='$package' versionCode='101403' " "$tmp/manifest.out" >/dev/null || fail package-version
launcher=$(sed -n "s/^launchable-activity: name='\([^']*\)'.*/\1/p" "$tmp/manifest.out")
[[ "$launcher" == com.alroy.pointify.MainActivity ]] || fail manifest-launcher-missing-or-unexpected
printf 'Verified manifest launcher: %s\n' "$launcher"
user=$(adb shell am get-current-user | tr -d '\r')
[[ "$user" =~ ^[0-9]+$ ]] || fail current-user
# sys.boot_completed can arrive before the foreground user's credential-encrypted
# storage is ready. Wait on the ActivityManager state for this exact test user.
user_state=
for ((attempt=0; attempt<45; attempt++)); do
    user_state=$(adb shell am get-started-user-state "$user" 2>/dev/null | tr -d '\r' || true)
    if [[ "$user_state" == RUNNING_UNLOCKED ]]; then break; fi
    sleep 2
done
if [[ "$user_state" != RUNNING_UNLOCKED ]]; then
    case "$user_state" in
        BOOTING|RUNNING_LOCKED|RUNNING_UNLOCKING|STOPPING|SHUTDOWN) printf 'Emulator user state: %s\n' "$user_state" ;;
        *) echo 'Emulator user state unavailable' ;;
    esac
    fail user-not-unlocked
fi
echo 'Emulator foreground user is RUNNING_UNLOCKED'
echo 'Phase: install official signed APK on fresh stock emulator'
adb install --user "$user" "$apk" || fail install
adb shell pm path --user "$user" "$package" | grep "^package:" >/dev/null || fail package-not-installed-for-current-user
adb shell am start --user "$user" -W -n "$package/$launcher" -a android.intent.action.MAIN -c android.intent.category.LAUNCHER >"$tmp/launch.out" || { cat "$tmp/launch.out"; fail launch; }
cat "$tmp/launch.out"
tr -d '\r' <"$tmp/launch.out" | grep -Fxq 'Status: ok' || fail launch-status
python3 scripts/smoke-signed-preview-1403-images.py
