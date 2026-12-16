#!/usr/bin/env bash
# Run identical, pinned CLI checks locally or in an unprivileged CI job.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"
tools="${POINTIFY_QUALITY_TOOLS:-${TMPDIR:-/tmp}/pointify-quality-tools}"
reports="${POINTIFY_QUALITY_REPORTS:-$root/build/quality-reports}"
mkdir -p "$tools" "$reports"

download() {
    local url="$1" file="$2" digest="$3"
    if ! printf '%s  %s\n' "$digest" "$file" | sha256sum --check --status; then
        curl --fail --location --silent --show-error --retry 3 "$url" --output "$file.tmp"
        printf '%s  %s\n' "$digest" "$file.tmp" | sha256sum --check
        mv "$file.tmp" "$file"
    fi
}

download 'https://github.com/ktlint/ktlint/releases/download/1.7.1/ktlint' \
    "$tools/ktlint-1.7.1" 'b596a05f09364e1997b644152683af12fef58944f3acfabdf78071f5a490eb98'
download 'https://github.com/detekt/detekt/releases/download/v2.0.0-alpha.3/detekt-cli-2.0.0-alpha.3-all.jar' \
    "$tools/detekt-cli-2.0.0-alpha.3-all.jar" 'dc71f1eb705fa87abac0d63a5ebb51868d6a6e64bc96eaf56cd2c2a889d2491d'
chmod +x "$tools/ktlint-1.7.1"
patterns=('app/src/**/*.kt' 'app/build.gradle.kts' 'build.gradle.kts' 'settings.gradle.kts')
if [[ "${1:-}" == '--format' ]]; then
    exec "$tools/ktlint-1.7.1" --format "${patterns[@]}"
fi
[[ $# -eq 0 ]] || { echo "Usage: $0 [--format]" >&2; exit 2; }
python3 scripts/check-localization.py --allow-ai-drafts
python3 scripts/test-localization.py
lint_status=0
detekt_status=0
"$tools/ktlint-1.7.1" --reporter=plain --reporter="checkstyle,output=$reports/ktlint.xml" "${patterns[@]}" || lint_status=$?
# Independent CLI avoids AGP 9 built-in Kotlin/Gradle plugin conflicts.
# This is syntax-based analysis, not compiler type-resolved analysis.
java -jar "$tools/detekt-cli-2.0.0-alpha.3-all.jar" \
    --input app/src --build-upon-default-config --config config/detekt.yml \
    --report "checkstyle:$reports/detekt.xml" || detekt_status=$?
printf 'ktlint=%s detekt=%s\n' "$lint_status" "$detekt_status"
if (( lint_status != 0 || detekt_status != 0 )); then exit 1; fi
