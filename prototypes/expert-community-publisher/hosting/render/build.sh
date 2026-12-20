#!/usr/bin/env bash
set -euo pipefail
host="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
r="$(cd "$host/../../.." && pwd -P)"
assets="$(mktemp -d)"
trap 'rm -rf -- "$assets"' EXIT
(cd "$assets"; bash "$host/vercel/fetch-provider-assets.sh")
bash "$host/stage-preview.sh" render "$assets/verified_assets" "$r/.pointify-render-worker"
python -m pip install --disable-pip-version-check -r "$r/.pointify-render-worker/requirements.txt"
if [[ "${POINTIFY_RENDER_PACKAGE_REGULAR_PNG:-0}" == 1 ]]; then
  bash "$host/render/package-regular-png-bookworm.sh" "$r/.pointify-render-worker"
fi
