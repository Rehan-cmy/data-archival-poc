#!/usr/bin/env bash
# Proof for the fixtures: counts, permission denials and grants. Prints counts/results only, never credentials.
# Uses privilege functions (not real INSERTs) for the positive checks so no sequence values are consumed.
set -uo pipefail
cd "$(dirname "$0")/.."
export MSYS_NO_PATHCONV=1
while IFS='=' read -r key value; do
  case "$key" in LOCAL_*_PASSWORD) export "$key=$value" ;; esac
done < <(tr -d '\r' < .env | grep -E '^LOCAL_[A-Z_]+=')
fail=0
ok()  { echo "PASS  $1"; }
bad() { echo "FAIL  $1"; fail=1; }
src() { docker exec -i darp-source-pg psql -q -tA -U "$1" -d "$2" -c "$3" 2>&1; }
tgt() { docker exec -i darp-target-pg psql -q -tA -U "$1" -d "$2" -c "$3" 2>&1; }
expect() { # name actual expected
  if [ "$2" = "$3" ]; then ok "$1 = $3"; else bad "$1: expected '$3' got '$2'"; fi
}

echo "== core (plan 5.2)"
for pair in customer:2 customer_business:2 system_master:3 customer_business_site:4; do
  expect "core.${pair%%:*} rows" "$(src darp_admin core "select count(*) from ${pair%%:*}")" "${pair##*:}"
done
expect "REGN rows" "$(src darp_admin core "select count(*) from system_master where type_identifier='REGN'")" 2
expect "sites without region" "$(src darp_admin core "select string_agg(id::text,',') from customer_business_site where region_id is null")" 112
expect "sites without time zone" "$(src darp_admin core "select string_agg(id::text,',') from customer_business_site where time_zone is null")" 113

echo "== ipd / ipd_restore (only the tables plan 5.3 defines; the other three need 00-research-findings.md)"
expect "ipd tables" "$(src darp_admin ipd "select string_agg(table_name,',' order by table_name) from information_schema.tables where table_schema='public'")" "discount_transaction,return_order_item,sales_order_item"
expect "ipd_restore tables" "$(tgt darp_admin ipd_restore "select string_agg(table_name,',' order by table_name) from information_schema.tables where table_schema='public'")" "discount_transaction,return_order_item,sales_order_item"
expect "ipd_restore sequence starts at 1 (uncalled)" "$(tgt darp_admin ipd_restore "select last_value||'/'||is_called from discount_transaction_id_seq")" "1/false"
expect "id sequence is owned by the column" "$(src darp_admin ipd "select pg_get_serial_sequence('discount_transaction','id')")" "public.discount_transaction_id_seq"
expect "pg_stat_statements preloaded" "$(src darp_admin postgres 'show shared_preload_libraries')" "pg_stat_statements"

echo "== permissions"
out="$(src darp_reader core "insert into customer values (99,'x',true)")"; [[ "$out" == *"permission denied"* ]] && ok "darp_reader INSERT denied on core" || bad "darp_reader INSERT on core: $out"
out="$(src darp_reader ipd "insert into discount_transaction default values")"; [[ "$out" == *"permission denied"* ]] && ok "darp_reader INSERT denied on ipd" || bad "darp_reader INSERT on ipd: $out"
expect "darp_reader can SELECT core.customer" "$(src darp_reader core 'select count(*) from customer')" 2
expect "darp_writer_test has INSERT on ipd" "$(src darp_writer_test ipd "select has_table_privilege('discount_transaction','INSERT')")" t
expect "darp_writer_test has no SELECT on ipd" "$(src darp_writer_test ipd "select has_table_privilege('discount_transaction','SELECT')")" f
out="$(src darp_writer_test core 'select 1')"; [[ "$out" == *"permission denied"* ]] && ok "darp_writer_test cannot connect to core" || bad "darp_writer_test on core: $out"
expect "darp_restorer has INSERT on ipd_restore" "$(tgt darp_restorer ipd_restore "select has_table_privilege('discount_transaction','INSERT')")" t
expect "darp_restorer has sequence USAGE" "$(tgt darp_restorer ipd_restore "select has_sequence_privilege('discount_transaction_id_seq','USAGE')")" t
out="$(docker exec -i darp-source-pg psql -q -tA -h 127.0.0.1 -U darp_admin -d postgres -c 'select 1' 2>&1)"; [[ "$out" == *"pg_hba.conf rejects"* || "$out" == *"no password supplied"* || "$out" == *"rejects connection"* ]] && ok "darp_admin refused over TCP" || bad "darp_admin over TCP: $out"
expect "meta database" "$(docker exec -i darp-meta-pg psql -q -tA -U darp -d darp -c 'select current_database()')" darp

echo "== mongo (plan 5.4, 5.5)"
docker exec -i -e LOCAL_MONGO_PASSWORD darp-mongo mongosh --port 57017 --quiet --file /fixtures/mongo/90-check.js 2>&1 | sed 's/^/      /'
if [ "$fail" -eq 0 ]; then echo "check-fixtures: all postgres checks passed (read the mongo lines above)"; else echo "check-fixtures: FAILED"; fi
exit "$fail"
