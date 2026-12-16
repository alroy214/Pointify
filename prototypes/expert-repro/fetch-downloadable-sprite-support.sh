#!/usr/bin/env bash
# CI fetches model metadata and licenses only. Users explicitly fetch the model data in-app.
set -euo pipefail
if [[ "$#" != 3 ]]; then echo "Usage: $0 NDK_ROOT NEW_INPUT_DIRECTORY NEW_OUTPUT_DIRECTORY" >&2; exit 2; fi
ndk=$1
inputs=$2
output=$3
base="https://huggingface.co/AnticPan/mini-pixel-art/resolve/bd954d7888f863e37a6af8846bb523bf6aec214f"
mkdir -m 700 "$inputs"
mkdir -p "$inputs/pointify-expert-sprites" "$inputs/licenses/pointify-expert-sprites"
fetch() {
  curl --proto '=https' --proto-redir '=https' --fail --silent --show-error --location \
    --retry 2 --retry-delay 2 --connect-timeout 15 --max-time 60 --max-filesize "$3" \
    "$1" --output "$2"
}
fetch "$base/palette.bin" "$inputs/pointify-expert-sprites/palette.bin" 12291
fetch "$base/vocab.json" "$inputs/pointify-expert-sprites/vocab.json" 192974
fetch "$base/LICENSE" "$inputs/licenses/pointify-expert-sprites/mini-pixel-art-LICENSE.txt" 1065
fetch "$base/NOTICE" "$inputs/licenses/pointify-expert-sprites/mini-pixel-art-NOTICE.txt" 907
bash "$(dirname "$0")/stage-downloadable-sprite.sh" "$ndk" "$inputs" "$output"
