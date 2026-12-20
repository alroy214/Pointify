#!/usr/bin/env bash
set -euo pipefail
root=https://huggingface.co/AnticPan/mini-pixel-art/resolve/bd954d7888f863e37a6af8846bb523bf6aec214f
mkdir -p verified_assets
fetch() {
  curl --proto '=https' --proto-redir '=https' -fLsS --retry 1 --connect-timeout 10 --max-time 50 --max-filesize "$3" "$root/$1" -o "verified_assets/$2.new"
  test "$(wc -c < "verified_assets/$2.new")" -eq "$3"
  printf '%s  %s\n' "$4" "verified_assets/$2.new" | sha256sum --check --status
  mv "verified_assets/$2.new" "verified_assets/$2"
}
fetch m-p1/model.onnx model.onnx 17670779 9463bbafc304d173488a736bfc1dac7c407883d8b792a5968fdb40637428e747
fetch vocab.json vocab.json 192974 a4568a00cc140e9b321f26a31bbed91dd15e9a664fa3f65b90e269d228456178
fetch palette.bin palette.bin 12291 c847f2c7a43df1354a77813c5dc68a2cefbcac211b0ac4159d7d91480a990650
