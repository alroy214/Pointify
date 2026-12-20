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
cd "$r/.pointify-render-worker"
# Qualification is opt-in and never enables publication or blocks existing routes.
if [[ "${POINTIFY_RENDER_PROBE_REGULAR_PNG:-0}" == 1 ]]; then
  if timeout --kill-after=2s 12s python -I regular_png_readiness.py; then
    echo "Pointify optional Regular PNG runtime qualified (probe only)."
  else
    echo "Pointify optional Regular PNG runtime not qualified; existing routes unchanged." >&2
  fi
fi
exec python -m gunicorn -c render-gunicorn.conf.py 'render_wsgi:create_app()'
