#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
backend="${1:?exact #188 recipe-v2 source path}"
lib="${2:?path to Gradle 9.3.1 lib directory}"
java="${JAVA_HOME:?set JAVA_HOME to JDK 17}/bin/java"
base="$root/community-feature/src/main/java/com/alroy/pointify/community"
native="$root/community-feature/firebase-adapter/src/main/java/com/alroy/pointify/community/firebase"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
deps="$lib/kotlin-stdlib-2.2.21.jar:$lib/kotlinx-coroutines-core-jvm-1.10.2.jar"
"$java" -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
  -jvm-target 17 -cp "$deps" -d "$out" \
  "$base/CommunityAccountPrivacyGateway.kt" "$base/PreviewAccountVisibilityGateway.kt" \
  "$native/PreviewPrivacyProof.kt" "$here/JoinedNativePrivacyConformance.kt"
PYTHONDONTWRITEBYTECODE=1 python3 "$here/run_joined_loopback.py" "$backend" \
  "$java" -cp "$out:$deps" com.alroy.pointify.community.JoinedNativePrivacyConformanceKt
