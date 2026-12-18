#!/usr/bin/env bash
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
version="$(cat "$root/VERSION")"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Invalid module version" >&2; exit 1; }
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT
mkdir "$work/main" "$work/test"
package="com/alroy/foundation/preferences"
artifact="$work/android-preferences-$version.jar"
javac --release 8 -Xlint:all,-options -Werror -d "$work/main" "$root/src/main/java/$package/PreferencePolicy.java"
jar --create --date=2026-01-01T00:00:00Z --file "$artifact" -C "$work/main" .
javac --release 8 -Xlint:all,-options -Werror -cp "$artifact" -d "$work/test" "$root/src/test/java/$package/PreferencePolicyContractTest.java"
java -cp "$artifact:$work/test" com.alroy.foundation.preferences.PreferencePolicyContractTest
( cd "$work"; sha256sum "$(basename "$artifact")" )
