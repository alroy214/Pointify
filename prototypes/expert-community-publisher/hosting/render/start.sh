#!/usr/bin/env bash
set -euo pipefail
r="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../../.." && pwd -P)"
# Optional operator-only Preview census. It never blocks or replaces normal startup.
if [[ "${POINTIFY_PREVIEW_ATTRIBUTION_ONCE:-}" == 1 &&
      "${RENDER:-}" == true &&
      "${GOOGLE_CLOUD_PROJECT:-}" == pointify-community-preview &&
      -z "${FIRESTORE_EMULATOR_HOST:-}" && -z "${FIREBASE_AUTH_EMULATOR_HOST:-}" &&
      "${RENDER_SERVICE_ID:-}" =~ ^srv-[a-z0-9]{16,64}$ &&
      "${RENDER_SERVICE_ID:-}" == "${POINTIFY_PREVIEW_ATTRIBUTION_SERVICE_ID:-}" &&
      "${RENDER_GIT_COMMIT:-}" =~ ^[a-f0-9]{40}$ &&
      "${RENDER_GIT_COMMIT:-}" == "${POINTIFY_PREVIEW_ATTRIBUTION_COMMIT:-}" &&
      "${POINTIFY_PREVIEW_ATTRIBUTION_START_EPOCH:-}" =~ ^[0-9]{10}$ &&
      "${POINTIFY_PREVIEW_ATTRIBUTION_END_EPOCH:-}" =~ ^[0-9]{10}$ ]]; then
  ( timeout --kill-after=2s 45s python -I "${BASH_SOURCE[0]%/*}/operator-readiness/readiness.py" \
      "$POINTIFY_PREVIEW_ATTRIBUTION_SERVICE_ID" "$POINTIFY_PREVIEW_ATTRIBUTION_COMMIT" \
      "$POINTIFY_PREVIEW_ATTRIBUTION_START_EPOCH" "$POINTIFY_PREVIEW_ATTRIBUTION_END_EPOCH" ) 2>/dev/null &
fi
# One bounded operator-only transport proof. Normal startup and gallery callbacks
# never depend on it. The receiving workflow implements no publication actions.
if [[ "${POINTIFY_RENDER_GALLERY_APP_PROOF_ONCE:-}" == 1 ]]; then
  ( timeout --kill-after=2s 14s python -I -c 'import runpy,sys; from pathlib import Path; src=Path(sys.argv[1]).resolve(); sys.path.insert(0,str(src.parent)); runpy.run_path(str(src),run_name="__main__")' "${BASH_SOURCE[0]%/*}/gallery_event_app_sender.py" ) 2>/dev/null &
fi
cd "$r/.pointify-render-worker"
if [[ -n "${POINTIFY_LEGACY_CREATORS_APPLY_COMMIT:-}" ]]; then
  ( timeout --kill-after=2s 72s python -m legacy_creator_migration ) 2>/dev/null &
fi
exec python -m gunicorn -c render-gunicorn.conf.py 'render_wsgi:create_app()'
