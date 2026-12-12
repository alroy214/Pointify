#!/usr/bin/env bash
# Keep build inputs equal to the combined lab even if this proposal itself is committed later.
set -euo pipefail
kit=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
root=$(git -C "$kit" rev-parse --show-toplevel)
git -C "$root" diff --quiet HEAD --
while read -r expected path; do
    actual=$(git -C "$root" rev-parse "HEAD:$path")
    if [[ "$actual" != "$expected" ]]; then
        echo "Combined Pointify source does not match the tested tree at $path" >&2
        exit 1
    fi
done < "$kit/expected-pointify-tree.txt"
test ! -d "$root/app/src/communityIntegration/assets"
test ! -d "$root/private-expert-lab/jniLibs"
test ! -d "$root/private-expert-lab/dependencies"
if env | grep '^POINTIFY_' >/dev/null; then
    echo "Pointify deploy/signing environment is not permitted in this job." >&2
    exit 1
fi
echo 'Pointify private build inputs match the exact combined lab source tree.'
