#!/usr/bin/env bash
set -eu -o pipefail
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
apk="$tmp/Pointify.0.2.34.Preview.1403.apk"
curl --proto '=https' --proto-redir '=https' -fsSL --max-time 120 -o "$apk" 'https://github.com/alroy214/Pointify/releases/download/pointify-pr-587-50811752281-2/Pointify.0.2.34.Preview.1403.apk'
printf '%s  %s\n' b5c4f71edbb5ebbd0cd9d77239432adf0c197145c79b710f714b6667338f5e8f "$apk" | sha256sum --check --status
build_tools=$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)
"$build_tools/apksigner" verify --print-certs "$apk" | grep '^Signer #1 certificate SHA-256 digest:'
package=com.alroy.pointify.preview
"$build_tools/aapt" dump badging "$apk" | sed -n '1p' | grep -F "name='$package' versionCode='1403'"
adb install "$apk"
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p "$package"
python3 scripts/smoke-signed-preview-1403-images.py
