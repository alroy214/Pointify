#!/usr/bin/env bash
# Offline source build. Receives the already verified vocab/palette staging data, not a network endpoint.
set -euo pipefail
if [[ $# != 3 ]]; then echo "Usage: $0 NDK_ROOT APPROVED_SPRITE_ASSET_DIR NEW_OUTPUT_DIR" >&2; exit 2; fi
ndk=$1
assets=$2
output=$3
base="$(cd -- "$(dirname -- "$0")/../.." && pwd)"
cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang"
[[ -x "$cc" ]]
(cd "$assets" && sha256sum --strict -c <<'PINS'
a4568a00cc140e9b321f26a31bbed91dd15e9a664fa3f65b90e269d228456178  pointify-expert-sprites/vocab.json
c847f2c7a43df1354a77813c5dc68a2cefbcac211b0ac4159d7d91480a990650  pointify-expert-sprites/palette.bin
6806b35915e66f01e18e3506c3df06c6c0e1f26d50456952da16f3cddd9b1d58  licenses/pointify-expert-sprites/mini-pixel-art-LICENSE.txt
6bdf6f3f24fc192e257cdd6d03dabb54914430c40408c05678f8bd53e90c76d7  licenses/pointify-expert-sprites/mini-pixel-art-NOTICE.txt
PINS
)
mkdir -m 700 -- "$output"
mkdir -p -- "$output/jniLibs/arm64-v8a" "$output/assets/pointify-expert-sprites" \
  "$output/assets/licenses/pointify-expert-sprites"
cp -- "$assets/pointify-expert-sprites/"{vocab.json,palette.bin} "$output/assets/pointify-expert-sprites/"
cp -- "$assets/licenses/pointify-expert-sprites/"mini-pixel-art-{LICENSE,NOTICE}.txt "$output/assets/licenses/pointify-expert-sprites/"
"$cc" -O3 -ffp-contract=fast -fPIC -shared -fvisibility=hidden -Wl,-z,max-page-size=16384 -Wl,--strip-all \
  "$base/app/src/spritePack/c/pointify-mp1.c" \
  "$base/app/src/spritePack/c/fire-motion-jni.c" \
  "$base/prototypes/expert-source-motion-v1/fire_motion_v1.c" \
  -o "$output/jniLibs/arm64-v8a/libpointify_sprite.so" -lm


