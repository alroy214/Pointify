#!/usr/bin/env bash
# Only called by the explicit existing Render build opt-in, into its new bundle.
set -euo pipefail
[[ "$#" == 1 ]] || exit 2
bundle=$(realpath "$1")
[[ -f "$bundle/regular_png_readiness.py" && ! -e "$bundle/regular-png-python" ]] || exit 2
[[ "${POINTIFY_RENDER_REGULAR_PNG_CAIRO_SHA256:-}" =~ ^[0-9a-f]{64}$ ]] || {
  echo "Missing reviewed Cairo file checksum for Regular PNG packaging." >&2
  exit 1
}
. /etc/os-release
[[ "$ID" == debian && "$VERSION_CODENAME" == bookworm ]] || exit 2
[[ "$(dpkg-query -W -f='${Version}' libcairo2:amd64)" == 1.16.0-7 ]] || exit 2
abi=$(python -I -c 'import platform,sys,sysconfig
if platform.machine() != "x86_64" or sys.implementation.name != "cpython" or sysconfig.get_config_var("Py_GIL_DISABLED"):
    raise SystemExit(2)
if sys.version_info[:2] == (3, 12):
    print("cp312")
elif sys.version_info[:3] == (3, 14, 10) and sys.version_info.releaselevel == "final":
    print("cp314")
else:
    raise SystemExit(2)')
case "$abi" in
  cp312) lock="$bundle/regular-png-bookworm.lock" ;;
  cp314) lock="$bundle/regular-png-bookworm-cp314.lock" ;;
  *) exit 2 ;;
esac
scratch=$(mktemp -d "$bundle/.regular-png-install.XXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
python -m pip --isolated install --disable-pip-version-check --index-url https://pypi.org/simple \
  --no-cache-dir --only-binary=:all: --no-deps --require-hashes --target "$scratch/site" \
  -r "$lock"
mv -- "$scratch/site" "$bundle/regular-png-python"
if ! python -I "$bundle/regular_png_readiness.py"; then
  mv -- "$bundle/regular-png-python" "$scratch/failed-site"
  echo "Pinned Regular PNG package failed its native/PNG qualification." >&2
  exit 1
fi
