#!/usr/bin/env bash
set -euo pipefail
r="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../../.." && pwd -P)"
cd "$r/.pointify-render-worker"
exec python -m gunicorn -c render-gunicorn.conf.py 'render_wsgi:create_app()'
