#!/usr/bin/env bash
# Prime root configuration without running any build/test tasks. Recover once
# from exactly the observed published Compose marker lookup failure.
set -euo pipefail

[[ $# -le 1 ]] || { echo "::error::Unexpected preflight arguments." >&2; exit 2; }
[[ $# -eq 0 || "$1" == -PpointifyPreview=true ]] || {
    echo "::error::Unexpected preflight property." >&2; exit 2;
}
log=$(mktemp)
trap 'rm -f -- "$log"' EXIT
if timeout --kill-after=15s 120s gradle --console=plain help "$@" >"$log" 2>&1; then
    cat "$log"
    exit 0
else
    code=$?
fi
cat "$log"
marker="Plugin [id: 'org.jetbrains.kotlin.plugin.compose', version: '2.4.21', apply: false] was not found in any of the following sources:"
module="could not resolve plugin artifact 'org.jetbrains.kotlin.plugin.compose:org.jetbrains.kotlin.plugin.compose.gradle.plugin:2.4.21'"
if [[ "$code" -ne 1 ]] ||
    [[ "$(grep -Fxc -- '* What went wrong:' "$log")" -ne 1 ]] ||
    ! grep -Fxq -- "$marker" "$log" ||
    ! grep -Fq -- "$module" "$log" ||
    grep -Eiq '(^> Task |could not compile|script compilation error|certificate|TLS handshake|unauthorized|forbidden|permission denied|status code (401|403)\b)' "$log"
then
    exit "$code"
fi
echo "::warning::Published Compose compiler marker 2.4.21 did not resolve. Rechecking Gradle configuration once, without changing pins or repositories."
timeout --kill-after=15s 120s gradle --console=plain help "$@"
