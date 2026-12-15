#!/usr/bin/env bash
# Stops the darp fixtures (project "darp" only). Data volumes are kept; use reset.sh to wipe them.
set -euo pipefail
cd "$(dirname "$0")/.."
docker compose -p darp down
