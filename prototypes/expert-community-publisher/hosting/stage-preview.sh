#!/usr/bin/env bash
# Build an isolated worker bundle without credentials; accepts only operator-approved pinned assets.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
repo="$(cd "$root/../.." && pwd -P)"
[[ "$#" == 3 && "$1" == render ]] || {
  echo "Usage: $0 render APPROVED_ASSET_DIRECTORY NEW_BUNDLE_DIRECTORY" >&2; exit 2;
}
platform=$1
asset_root=$(realpath "$2")
dest=$3
(
  cd "$asset_root"
  sha256sum --check --status <<'PINS'
9463bbafc304d173488a736bfc1dac7c407883d8b792a5968fdb40637428e747  model.onnx
a4568a00cc140e9b321f26a31bbed91dd15e9a664fa3f65b90e269d228456178  vocab.json
c847f2c7a43df1354a77813c5dc68a2cefbcac211b0ac4159d7d91480a990650  palette.bin
PINS
)
mkdir -m 700 "$dest"
cp -r "$root/hosting/$platform/." "$dest/"
cp "$root"/{firestore_server,pointify_sprite_renderer,expert_staging,expert_media_ingest,expert_recipe}.py "$dest/"
cp "$root/recipe-v2"/{pointify_recipe_worker,read_recipe_slot,firestore_claim,backup_routing,publication_limits,render_lease,recipe_noise,validate_recipe,render_recipe,publication_gateway,trusted_dispatch,bridge_receipt,protected_primary}.py "$dest/"
cp "$root/hosting/preview_mount.py" "$dest/"
cp "$root/requirements.txt" "$dest/requirements.txt"
printf 'google-auth==2.45.0\nrequests==2.32.5\n' >> "$dest/requirements.txt"
if [[ "$platform" == render ]]; then
  cat "$dest/requirements-render.txt" >> "$dest/requirements.txt"
  cp "$repo/scripts"/firebase_gallery_{vector,regular_png,artifacts,attribution,catalog,projection}.py "$dest/"
  cp "$repo/scripts"/firebase_library_{exact_top,source_snapshot,visibility_review,transport_scope}.py "$dest/"
  cp "$repo/prototypes/regular-gallery-final-artifact"/{regular_commit_prepare,regular_final_contract,regular_firestore_contract}.py "$dest/"
fi
mkdir "$dest/verified_assets"
cp "$asset_root"/{model.onnx,vocab.json,palette.bin} "$dest/verified_assets/"
cc -O3 -std=c11 -ffp-contract=off -shared -fPIC "$repo/app/src/spritePack/c/pointify-mp1.c" \
  -lm -o "$dest/verified_assets/pointify-mp1.so"
