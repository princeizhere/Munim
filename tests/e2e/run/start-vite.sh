#!/bin/bash
# Starts the client's Vite on 127.0.0.1:5193, proxying /api and /ws to the server on :8093.
# Uses its own cache folder, so it can run next to the normal dev server on 5173.
# Other ports: E2E_WEB_PORT (Vite) and E2E_API_PORT (the server it proxies to).
# Another copy of the client (a commit's, from git archive, with its node_modules): E2E_CLIENT_DIR.
DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$DIR/../../.." && pwd)"
cd "${E2E_CLIENT_DIR:-$ROOT/client}" || exit 1
WEB_PORT="${E2E_WEB_PORT:-5193}"
API_PORT="${E2E_API_PORT:-8093}"
DEV_HOST=127.0.0.1 DEV_ALLOWED_HOSTS="${E2E_ALLOWED_HOSTS:-}" DEV_PORT="$WEB_PORT" DEV_API="http://127.0.0.1:$API_PORT" DEV_CACHE_DIR="$DIR/../.vite-cache${E2E_RUN_TAG:-}" \
  nohup ./node_modules/.bin/vite > "$DIR/vite${E2E_RUN_TAG:-}.log" 2>&1 &
echo $! > "$DIR/vite${E2E_RUN_TAG:-}.pid"
echo "vite pid $(cat "$DIR/vite${E2E_RUN_TAG:-}.pid") on :$WEB_PORT"
