#!/usr/bin/env bash
# Starts the darp fixtures, sets up replica set, users and schemas, and seeds only when the marker is absent.
set -euo pipefail
cd "$(dirname "$0")/.."
export MSYS_NO_PATHCONV=1

# .env: simple KEY=VALUE lines; strip CR in case it was saved with Windows line endings.
while IFS='=' read -r key value; do
  case "$key" in LOCAL_*_PASSWORD) export "$key=$value" ;; esac
done < <(tr -d '\r' < .env | grep -E '^LOCAL_[A-Z_]+=')

"$BASH" scripts/doctor.sh
docker compose -p darp up -d --wait

src_sql()  { local db="$1" f="$2"; docker exec -i -e LOCAL_SOURCE_PG_PASSWORD -e LOCAL_WRITER_TEST_PG_PASSWORD darp-source-pg \
               psql -q -v ON_ERROR_STOP=1 -U darp_admin -d "$db" -f "/fixtures/pg/$f"; }
tgt_sql()  { local db="$1" f="$2"; docker exec -i -e LOCAL_TARGET_PG_PASSWORD darp-target-pg \
               psql -q -v ON_ERROR_STOP=1 -U darp_admin -d "$db" -f "/fixtures/pg/$f"; }
mongo_js() { docker exec -i -e LOCAL_MONGO_PASSWORD darp-mongo mongosh --port 57017 --quiet --file "/fixtures/mongo/$1"; }

echo "== postgres: the setup superuser darp_admin is usable only through the container socket"
for c in darp-source-pg darp-target-pg; do
  docker exec "$c" sh -c 'grep -q "darp_admin all reject" "$PGDATA/pg_hba.conf" || sed -i "1i host all darp_admin all reject" "$PGDATA/pg_hba.conf"'
  docker exec "$c" psql -U darp_admin -d postgres -qtA -c "select pg_reload_conf()" >/dev/null
done

echo "== mongo: replica set and users"
mongo_js 00-init-rs.js
mongo_js 10-users.js

echo "== source postgres: roles, databases, schemas, grants"
src_sql postgres 00-source-roles.sql
src_sql core 10-core.sql
src_sql core 30-grants-source.sql
src_sql ipd 20-ipd-defined.sql
src_sql ipd 30-grants-source.sql
src_sql ipd 31-grants-writer-test.sql

echo "== target postgres: roles, database, schemas, grants"
tgt_sql postgres 01-target-roles.sql
tgt_sql ipd_restore 20-ipd-defined.sql
tgt_sql ipd_restore 32-grants-restorer.sql

echo "== source postgres: seed ipd (skipped when activity_audit already has rows; one transaction, all or nothing)"
dit_rows="${SEED_DIT_ROWS:-$(tr -d '\r' < .env | sed -n 's/^SEED_DIT_ROWS=//p' | head -1)}"
dit_rows="${dit_rows:-2000000}"
# whole number 1..12,000,000 without leading zeros (12M is the plan's large option)
if ! [[ "$dit_rows" =~ ^[1-9][0-9]{0,7}$ ]] || [ "$dit_rows" -gt 12000000 ]; then
  echo "SEED_DIT_ROWS must be a whole number from 1 to 12000000"; exit 1
fi
seeded="$(docker exec -i darp-source-pg psql -qtA -v ON_ERROR_STOP=1 -U darp_admin -d ipd -c 'select exists (select 1 from activity_audit)')" \
  || { echo "could not check whether ipd is seeded; not seeding"; exit 1; }
if [ "$seeded" = "t" ]; then
  echo "ipd already seeded; skipping (a changed SEED_DIT_ROWS is ignored until scripts/reset.sh reseeds)"
elif [ "$seeded" = "f" ]; then
  echo "seeding ipd: 200000 activity_audit, ${dit_rows} discount_item_transaction (this can take a few minutes)"
  docker exec -i darp-source-pg psql -q -1 -v ON_ERROR_STOP=1 -v dit_rows="$dit_rows" -U darp_admin -d ipd -f /fixtures/pg/40-seed-ipd.sql >/dev/null
else
  echo "unexpected answer while checking whether ipd is seeded; not seeding"; exit 1
fi

echo "== mongo: seed (skipped when the marker exists)"
mongo_js 20-seed-api-audit-log.js

echo "fixtures ready"
