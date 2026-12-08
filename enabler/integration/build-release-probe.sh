#!/usr/bin/env bash
set -euo pipefail
tools="$ANDROID_HOME/build-tools/37.0.0"
platform="$ANDROID_HOME/platforms/android-36/android.jar"
source_dir=enabler/integration/release-probe
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes" "$work/dex" lab-runtime
javac --release 8 -classpath "$platform" -d "$work/classes" "$source_dir/ReleaseProbe.java"
jar cf "$work/classes.jar" -C "$work/classes" .
"$tools/d8" --min-api 29 --lib "$platform" --output "$work/dex" "$work/classes.jar"
"$tools/aapt" package -f -M "$source_dir/AndroidManifest.xml" -I "$platform" -F "$work/base.apk"
cp "$work/base.apk" "$work/dex/probe.apk"
(cd "$work/dex" && "$tools/aapt" add probe.apk classes.dex)
cp "$work/dex/probe.apk" lab-runtime/release-probe-unsigned.apk
# The probe uses only the Android platform and Java standard library.
"$tools/dexdump" -l plain "$work/dex/classes.dex" > "$work/dex.txt"
grep -Fq 'Lcom/alroy/pointify/releaseprobe/ReleaseProbe;' "$work/dex.txt"
if grep -Eq 'Class descriptor.*L(kotlin|androidx)/' "$work/dex.txt"; then
  echo "Unexpected external runtime in standalone release probe" >&2
  exit 1
fi
