#!/usr/bin/env bash
# Only called by the explicit existing Render build opt-in, into its new bundle.
set -euo pipefail
[[ "$#" == 1 ]] || exit 2
script_root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
preflight() {
  . /etc/os-release
  [[ "$ID" == debian && "$VERSION_CODENAME" == bookworm ]] || return 1
  [[ "$(dpkg-query -W -f='${Version}' libcairo2:amd64)" == 1.16.0-7 ]] || return 1
  python -I -c 'import platform,sys; sys.exit(not (platform.machine()=="x86_64" and sys.implementation.name=="cpython" and sys.version_info[:2]==(3,12)))' || return 1
  local expected path actual
  expected=$(cat "$script_root/regular-png-native-bookworm.sha256") || return 1
  [[ "$expected" =~ ^[0-9a-f]{64}$ ]] || return 1
  path=$(realpath -e /usr/lib/x86_64-linux-gnu/libcairo.so.2) || return 1
  actual=$(sha256sum -- "$path") || return 1
  [[ "${actual%% *}" == "$expected" ]]
}
if ! preflight; then
  echo "Regular PNG packaging requires the reviewed Bookworm CPython and Cairo ELF." >&2
  exit 1
fi
[[ "$1" != --preflight ]] || exit 0
bundle=$(realpath "$1")
[[ -f "$bundle/regular_png_readiness.py" && ! -e "$bundle/regular-png-python" ]] || exit 2
scratch=$(mktemp -d "$bundle/.regular-png-install.XXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
python -m pip --isolated install --disable-pip-version-check --index-url https://pypi.org/simple \
  --no-cache-dir --only-binary=:all: --no-deps --require-hashes --target "$scratch/site" \
  -r "$bundle/regular-png-bookworm.lock"
mv -- "$scratch/site" "$bundle/regular-png-python"
if ! python -I "$bundle/regular_png_readiness.py"; then
  mv -- "$bundle/regular-png-python" "$scratch/failed-site"
  echo "Pinned Regular PNG package failed its native/PNG qualification." >&2
  exit 1
fi
