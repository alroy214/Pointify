#!/usr/bin/env bash
set -euo pipefail

log="$(mktemp)"
trap 'rm -f "$log"' EXIT

if gradle --console=plain "$@" 2>&1 | tee "$log"; then
    exit 0
fi

# Only retry dependency resolution before instrumentation, never an Android assertion.
if grep -Fq "Could not resolve all files for configuration ':app:_internal-unified-test-platform-" "$log" &&
   grep -Eq "Received status code 429 from server: Too Many Requests" "$log" &&
   ! grep -Eq 'INSTRUMENTATION_(STATUS|CODE)|Tests run:|There were failing tests|\.xml: FAILED' "$log"; then
    echo "::warning::Maven rate limited test-runner dependency resolution; retrying once after 20 seconds"
    sleep 20
    gradle --console=plain "$@"
else
    exit 1
fi
