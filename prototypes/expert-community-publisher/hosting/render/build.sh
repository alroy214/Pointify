#!/usr/bin/env bash
set -euo pipefail
host="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
r="$(cd "$host/../../.." && pwd -P)"
# Reject only an explicit Regular package build before downloading shared assets.
if [[ "${POINTIFY_RENDER_PACKAGE_REGULAR_PNG:-0}" == 1 ]]; then
  bash "$host/render/package-regular-png-bookworm.sh" --preflight
fi
assets="$(mktemp -d)"
trap 'rm -rf -- "$assets"' EXIT
(cd "$assets"; bash "$host/vercel/fetch-provider-assets.sh")
bash "$host/stage-preview.sh" render "$assets/verified_assets" "$r/.pointify-render-worker"
python -m pip install --disable-pip-version-check -r "$r/.pointify-render-worker/requirements.txt"
if [[ "${POINTIFY_RENDER_PACKAGE_REGULAR_PNG:-0}" == 1 ]]; then
  bash "$host/render/package-regular-png-bookworm.sh" "$r/.pointify-render-worker"
fi
# Separate package opt-in only; never inject visibility dependencies or enable routes.
case "${POINTIFY_RENDER_BUILD_NATIVE_VISIBILITY:-0}" in
  0) ;;
  1) bash "$host/render/build-native-visibility-runtime.sh" "$r/.pointify-render-worker";;
  *) echo "Invalid native visibility build option" >&2; exit 1;;
esac
