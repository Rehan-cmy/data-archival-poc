#!/usr/bin/env bash
# Tool shims for Git Bash on Windows (plan 4.3). Source this file; do not execute it.
# Container names: darp-meta-pg, darp-source-pg, darp-target-pg, darp-mongo.
# Passwords are never passed on a command line here; containers use their own trust/env setup.

psql_src()  { docker exec -i darp-source-pg psql "$@"; }
psql_tgt()  { docker exec -i darp-target-pg psql "$@"; }
psql_meta() { docker exec -i darp-meta-pg psql "$@"; }

mongosh() { docker exec -i darp-mongo mongosh --quiet "$@"; }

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
