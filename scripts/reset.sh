#!/usr/bin/env bash
# Drops the darp fixture volumes (project "darp" only) and rebuilds and reseeds everything.
set -euo pipefail
cd "$(dirname "$0")/.."
docker compose -p darp down -v
exec "$BASH" scripts/up.sh
