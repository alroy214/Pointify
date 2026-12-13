#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
upstream="${1:?exact official android/keyattestation v0.4 checkout}"
expected=621149c4ebaeeea844d6f43098687c73c4d370a3
test "$(git -C "$upstream" rev-parse HEAD)" = "$expected"
git -C "$upstream" diff --quiet HEAD -- roots.json testdata/tegu/sdk36/TEE_EC_2026_ROOT.pem
out="$(mktemp -d)"; trap 'rm -rf "$out"' EXIT
"${JAVA_HOME:+$JAVA_HOME/bin/}javac" --release 17 -d "$out" "$here/KeystorePossession.java" "$here/CryptoFixture.java"
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$out" com.alroy.pointify.preview.keystore.CryptoFixture "$upstream"
