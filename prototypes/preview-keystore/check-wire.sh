#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
upstream="${1:?official android/keyattestation v0.4 checkout}"
gradle="${2:?Gradle executable}"
expected=621149c4ebaeeea844d6f43098687c73c4d370a3
test "$(git -C "$upstream" rev-parse HEAD)" = "$expected"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
git -C "$upstream" archive "$expected" | tar -x -C "$tmp"
mkdir -p "$tmp/src/test/java"
cp "$here/KeystorePossession.java" "$tmp/src/test/java/"
cp "$here/PreviewKeystoreCandidate.kt" "$here/PointifyKeystoreEnvelopeTest.kt" \
    "$here/android/KeystoreEnvelopeWriter.kt" "$here/wire/KeystoreEnvelopeVerifier.kt" \
    "$here/wire/PointifyKeystoreInteropTest.kt" "$tmp/src/test/kotlin/"
cd "$tmp"
"$gradle" --no-daemon --console=plain test --tests '*PointifyKeystoreEnvelopeTest' --tests '*PointifyKeystoreInteropTest'
