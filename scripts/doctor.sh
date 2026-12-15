#!/usr/bin/env bash
# Pre-flight for the local fixtures (plan 5.1). Prints PASS/FAIL per check; never prints values.
set -u
cd "$(dirname "$0")/.."
fail=0
pass() { echo "PASS  $1"; }
bad()  { echo "FAIL  $1"; fail=1; }
warn() { echo "WARN  $1"; }

if docker info >/dev/null 2>&1; then pass "docker daemon reachable"; else bad "docker daemon not reachable (start Docker Desktop and wait for 'docker info')"; fi

listening() { netstat -ano 2>/dev/null | grep LISTENING | grep -qE "[:.]$1[[:space:]]"; }
ours="$(docker ps --filter 'label=com.docker.compose.project=darp' --format '{{.Ports}}' 2>/dev/null)"
for p in 55432 55433 55434 57017; do
  if listening "$p"; then
    if grep -q "127.0.0.1:$p->" <<<"$ours"; then pass "port $p in use by a darp container"; else bad "port $p is in use by another program"; fi
  else
    pass "port $p free"
  fi
done
for p in 8095 5175; do
  if listening "$p"; then warn "app port $p is in use (fine if the backend/UI is running)"; else pass "app port $p free"; fi
done

if [ -f .env ]; then
  for v in LOCAL_SOURCE_PG_PASSWORD LOCAL_TARGET_PG_PASSWORD LOCAL_MONGO_PASSWORD LOCAL_META_PG_PASSWORD LOCAL_WRITER_TEST_PG_PASSWORD; do
    if tr -d '\r' < .env | grep -qE "^$v=.+"; then pass ".env defines $v"; else bad ".env is missing a value for $v"; fi
  done
else
  bad ".env not found (copy .env.example and fill it in)"
fi

free_gb() { df -Pk "$1" 2>/dev/null | awk 'NR==2{printf "%d", $4/1048576}'; }
repo_free="$(free_gb .)"
docker_drive="$(printf '%s' "${LOCALAPPDATA:-C}" | cut -c1 | tr 'A-Z' 'a-z')"
docker_free="$(free_gb "/$docker_drive")"
if [ "${repo_free:-0}" -ge 10 ]; then pass "repo drive has ${repo_free} GB free (need 10)"; else bad "repo drive has ${repo_free:-?} GB free (need 10)"; fi
if [ "${docker_free:-0}" -ge 10 ]; then pass "docker drive (${docker_drive}:) has ${docker_free} GB free (need 10)"; else bad "docker drive (${docker_drive}:) has ${docker_free:-?} GB free (need 10)"; fi

dit_rows="${SEED_DIT_ROWS:-$(tr -d '\r' < .env 2>/dev/null | sed -n 's/^SEED_DIT_ROWS=//p' | head -1)}"
dit_rows="${dit_rows:-2000000}"
if ! [[ "$dit_rows" =~ ^[1-9][0-9]{0,7}$ ]] || [ "$dit_rows" -gt 12000000 ]; then
  bad "SEED_DIT_ROWS must be a whole number from 1 to 12000000"
elif [ "$dit_rows" -gt 2000000 ]; then
  if [ "${docker_free:-0}" -ge 40 ]; then pass "SEED_DIT_ROWS above 2M and the docker drive has ${docker_free} GB free (need 40)"; else bad "SEED_DIT_ROWS above 2M needs 40 GB free on the docker drive (has ${docker_free:-?})"; fi
else
  pass "SEED_DIT_ROWS within the default size"
fi

if [ "$fail" -eq 0 ]; then echo "doctor: all checks passed"; else echo "doctor: FAILED"; fi
exit "$fail"
