#!/usr/bin/env bash
# Tool shims for Git Bash on Windows (plan 4.3). Source this file; do not execute it.
# Container names: darp-meta-pg, darp-source-pg, darp-target-pg, darp-mongo.
# Postgres shims use the container's local socket (no password). The mongosh shim authenticates as the
# setup user with LOCAL_MONGO_PASSWORD, which must be exported in the calling shell; the value is read
# inside the container, never placed on the host command line.
export MSYS_NO_PATHCONV=1

psql_src()  { docker exec -i darp-source-pg psql "$@"; }
psql_tgt()  { docker exec -i darp-target-pg psql "$@"; }
psql_meta() { docker exec -i darp-meta-pg psql "$@"; }

mongosh() {
  docker exec -i -e LOCAL_MONGO_PASSWORD darp-mongo sh -c \
    'exec mongosh --quiet --port 57017 -u darp_root -p "$LOCAL_MONGO_PASSWORD" --authenticationDatabase admin "$@"' sh "$@"
}

jq() {
  if command -v jq.exe >/dev/null 2>&1; then
    command jq "$@"
  else
    docker run --rm -i ghcr.io/jqlang/jq:latest "$@"
  fi
}

# zstd: host binary if present, else an Alpine container. Only the "-t" test form is shimmed.
zstd() {
  if command -v zstd.exe >/dev/null 2>&1; then
    command zstd "$@"
  else
    docker run --rm -i alpine:3 sh -c 'apk add --no-cache zstd >/dev/null && zstd "$@"' zstd "$@"
  fi
}

# Always curl.exe (never the PowerShell alias), always 127.0.0.1 in URLs.
curl() { curl.exe "$@"; }
