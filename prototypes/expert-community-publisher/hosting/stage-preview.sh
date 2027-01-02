#!/usr/bin/env bash
# Build an isolated worker bundle without credentials; accepts only operator-approved pinned assets.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
repo="$(cd "$root/../.." && pwd -P)"
[[ "$#" == 3 && ( "$1" == vercel || "$1" == render ) ]] || {
  echo "Usage: $0 vercel|render APPROVED_ASSET_DIRECTORY NEW_BUNDLE_DIRECTORY" >&2; exit 2;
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
cp "$root"/{firestore_server,pointify_sprite_renderer,expert_staging,expert_media_ingest,expert_recipe,expert_credit_projection}.py "$dest/"
cp "$root/recipe-v2"/{pointify_recipe_worker,read_recipe_slot,firestore_claim,backup_routing,publication_limits,render_lease,recipe_noise,validate_recipe,render_recipe,publication_gateway,creator_portfolio_enrollment,legacy_creator_migration,trusted_dispatch,bridge_receipt,protected_primary}.py "$dest/"
cp "$root/hosting/preview_mount.py" "$dest/"
cp "$root/hosting/generation_enrollment.py" "$dest/"
cp "$root/requirements.txt" "$dest/requirements.txt"
printf 'google-auth==2.45.0\nrequests==2.32.5\n' >> "$dest/requirements.txt"
if [[ "$platform" == render ]]; then
  cp "$root/expert_image_postcommit.py" "$dest/"
  cp "$repo/scripts/firebase_expert_image_pages.py" "$dest/"
  cp "$repo/scripts"/firebase_gallery_{catalog,projection,sources,attribution,vector,artifacts,render_guest}.py "$dest/"
  cp "$repo/scripts"/{firebase_gallery_regular_png,creator_portfolio_guest,creator_guest_transport_scope,regular_native_read_batch}.py "$dest/"
  cp "$repo/scripts/firebase_library_legacy_assets.py" "$dest/"
  cp "$repo/scripts/firebase_library_legacy_review.py" "$dest/"
  cp "$repo/scripts"/firebase_library_{exact_top,source_snapshot,visibility_review,transport_scope,legacy_witness}.py "$dest/"
  # Private manifest delegate only; existing Render start does not mount it.
  cp "$repo/scripts"/{stage_public_cursor_library,public_cursor_library_manifest_wsgi}.py "$dest/"
  cp "$repo/prototypes/regular-gallery-final-artifact"/{regular_commit_prepare,regular_final_contract,regular_firestore_contract,regular_content_replacement,gallery_event_v2_contract,regular_event_v2_adapter,regular_downstream_outcome,regular_firebase_direct,direct_index,regular_web_projection}.py "$dest/"
  cat "$dest/requirements-render.txt" >> "$dest/requirements.txt"
  # Optional import surface only; existing start command passes no visibility dependencies.
  cp "$root/http_gateway.py" "$dest/"
  cp "$root/recipe-v2"/{account_visibility_transport,durable_visibility_proof_demo,vector_account_visibility,visibility_app_proof_demo,preview_native_visibility_function,preview_visibility_native_ingress,preview_google_keystore_provider,preview_google_keystore_status,preview_visibility_firebase_admin,preview_visibility_firebase_rest,preview_visibility_spark_policy}.py "$dest/"
fi
mkdir "$dest/verified_assets"
cp "$asset_root"/{model.onnx,vocab.json,palette.bin} "$dest/verified_assets/"
cc -O3 -std=c11 -ffp-contract=off -shared -fPIC "$repo/app/src/spritePack/c/pointify-mp1.c" \
  -lm -o "$dest/verified_assets/pointify-mp1.so"
