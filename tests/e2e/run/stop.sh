#!/bin/bash
# Stops only the server and Vite started by start-server.sh / start-vite.sh (saved PIDs).
DIR="$(cd "$(dirname "$0")" && pwd)"
for f in server vite; do
  if [ -f "$DIR/$f${E2E_RUN_TAG:-}.pid" ]; then
    pid=$(cat "$DIR/$f${E2E_RUN_TAG:-}.pid")
    kill "$pid" 2>/dev/null && echo "stopped $f ($pid)" || echo "$f ($pid) not running"
    rm -f "$DIR/$f${E2E_RUN_TAG:-}.pid"
  fi
done
