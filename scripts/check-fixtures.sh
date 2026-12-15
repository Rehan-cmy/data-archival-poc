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

echo "== ipd / ipd_restore: tables, columns, indexes, constraints (against fixtures/ipd-column-metadata.md)"
SIX="activity_audit,activity_audit_change,discount_item_transaction,discount_transaction,return_order_item,sales_order_item"
expect "ipd tables" "$(src darp_admin ipd "select string_agg(table_name,',' order by table_name) from information_schema.tables where table_schema='public'")" "$SIX"
expect "ipd_restore tables" "$(tgt darp_admin ipd_restore "select string_agg(table_name,',' order by table_name) from information_schema.tables where table_schema='public'")" "$SIX"
expect "ipd_restore sequence starts at 1 (uncalled)" "$(tgt darp_admin ipd_restore "select last_value||'/'||is_called from discount_transaction_id_seq")" "1/false"
expect "id sequence is owned by the column" "$(src darp_admin ipd "select pg_get_serial_sequence('discount_transaction','id')")" "public.discount_transaction_id_seq"
expect "pg_stat_statements preloaded" "$(src darp_admin postgres 'show shared_preload_libraries')" "pg_stat_statements"
for t in activity_audit:41 activity_audit_change:13 discount_item_transaction:22; do
  expect "ipd.${t%%:*} column count" "$(src darp_admin ipd "select count(*) from information_schema.columns where table_schema='public' and table_name='${t%%:*}'")" "${t##*:}"
  expect "ipd_restore.${t%%:*} column count" "$(tgt darp_admin ipd_restore "select count(*) from information_schema.columns where table_schema='public' and table_name='${t%%:*}'")" "${t##*:}"
done

# Expected columns come from the metadata file (name, order, type, nullability); never recomputed from the DDL.
md_cols="$(tr -d '\r' < fixtures/ipd-column-metadata.md | awk -F'|' '
  /^## [a-z_]+ \(/ { t=$0; sub(/^## /,"",t); sub(/ .*/,"",t) }
  /^\| [0-9]+ \|/ { for(i=1;i<=6;i++) gsub(/^ +| +$/,"",$i); ty=$4; sub(/^varchar\(/,"character varying(",ty); print t "|" $2 "|" $3 "|" ty "|" $5 }')"
cols_sql="select c.relname||'|'||a.attnum||'|'||a.attname||'|'||format_type(a.atttypid,a.atttypmod)||'|'||case when a.attnotnull then 'NO' else 'YES' end
  from pg_attribute a join pg_class c on c.oid=a.attrelid join pg_namespace n on n.oid=c.relnamespace
  where n.nspname='public' and c.relkind='r' and c.relname in ('activity_audit','activity_audit_change','discount_item_transaction') and a.attnum>0 and not a.attisdropped
  order by c.relname, a.attnum"
expect "metadata file has 76 column rows" "$(printf '%s\n' "$md_cols" | grep -c .)" 76
expect "ipd columns equal the metadata file (name, order, type, nullability)" "$(src darp_admin ipd "$cols_sql" | md5sum | cut -d' ' -f1)" "$(printf '%s\n' "$md_cols" | md5sum | cut -d' ' -f1)"
expect "ipd_restore columns equal the metadata file" "$(tgt darp_admin ipd_restore "$cols_sql" | md5sum | cut -d' ' -f1)" "$(printf '%s\n' "$md_cols" | md5sum | cut -d' ' -f1)"

defaults_sql="select c.relname||'.'||a.attname||'='||pg_get_expr(d.adbin,d.adrelid) from pg_attrdef d join pg_attribute a on a.attrelid=d.adrelid and a.attnum=d.adnum join pg_class c on c.oid=d.adrelid
  where c.relname in ('activity_audit','activity_audit_change','discount_item_transaction') and c.relnamespace='public'::regnamespace order by c.relname collate \"C\", a.attname collate \"C\""
want_defaults="activity_audit.id=nextval('activity_audit_id_seq'::regclass)
activity_audit_change.id=nextval('activity_audit_change_id_seq'::regclass)
activity_audit_change.redacted=false"
expect "column defaults (only those; discount_item_transaction.id has none)" "$(src darp_admin ipd "$defaults_sql")" "$want_defaults"
expect "ipd_restore column defaults" "$(tgt darp_admin ipd_restore "$defaults_sql")" "$want_defaults"

idx_sql="select tablename||':'||string_agg(indexname,',' order by indexname) from pg_indexes where schemaname='public' and tablename in ('activity_audit','activity_audit_change','discount_item_transaction') group by tablename order by tablename"
want_idx="activity_audit:activity_audit_pkey,idx_activity_audit_correlation,idx_activity_audit_encounter_audit_log,idx_activity_audit_entity_ts,idx_activity_audit_patient_ts,idx_activity_audit_tenant_ts,idx_activity_audit_update_price_site_ts,idx_activity_audit_user_ts
activity_audit_change:activity_audit_change_pkey,idx_activity_audit_change_audit_id
discount_item_transaction:discount_item_transaction_pkey,idx_discount_item_transaction_sales_order_item_id,idx_dit_soi,idx_dit_soi_id_active"
expect "ipd indexes" "$(src darp_admin ipd "$idx_sql")" "$want_idx"
expect "ipd_restore indexes" "$(tgt darp_admin ipd_restore "$idx_sql")" "$want_idx"
idxdef_sql="select indexname||' => '||regexp_replace(indexdef,'^.* USING ','') from pg_indexes where schemaname='public' and tablename in ('activity_audit','activity_audit_change','discount_item_transaction') and indexname not like '%pkey' order by indexname collate \"C\""
want_idxdef="idx_activity_audit_change_audit_id => btree (audit_id)
idx_activity_audit_correlation => btree (correlation_id) WHERE (correlation_id IS NOT NULL)
idx_activity_audit_encounter_audit_log => btree (customer_business_id, encounter_id, activity_timestamp DESC, id DESC)
idx_activity_audit_entity_ts => btree (customer_business_id, entity_type, entity_id, activity_timestamp DESC, id DESC)
idx_activity_audit_patient_ts => btree (customer_business_id, core_patient_id, activity_timestamp DESC, id DESC) WHERE (core_patient_id IS NOT NULL)
idx_activity_audit_tenant_ts => btree (customer_business_id, activity_timestamp DESC, id DESC)
idx_activity_audit_update_price_site_ts => btree (site_id, activity_timestamp) WHERE ((entity_type)::text = 'UPDATE-PRICE'::text)
idx_activity_audit_user_ts => btree (customer_business_id, user_id, activity_timestamp DESC, id DESC)
idx_discount_item_transaction_sales_order_item_id => btree (sales_order_item_id, active)
idx_dit_soi => btree (sales_order_item_id) WHERE (active = true)
idx_dit_soi_id_active => btree (sales_order_item_id) WHERE (active = true)"
expect "ipd index definitions (columns, DESC, partial predicates)" "$(src darp_admin ipd "$idxdef_sql")" "$want_idxdef"
expect "ipd_restore index definitions" "$(tgt darp_admin ipd_restore "$idxdef_sql")" "$want_idxdef"

con_sql="select conrelid::regclass||':'||string_agg(conname||'/'||contype::text,',' order by conname collate \"C\") from pg_constraint where connamespace='public'::regnamespace and conrelid::regclass::text in ('activity_audit','activity_audit_change','discount_item_transaction') group by conrelid order by conrelid::regclass::text collate \"C\""
want_con="activity_audit:activity_audit_activity_type_check/c,activity_audit_operation_status_check/c,activity_audit_pkey/p
activity_audit_change:activity_audit_change_audit_id_fkey/f,activity_audit_change_pkey/p
discount_item_transaction:discount_item_transaction_pkey/p,fk7axipbvpftax2o7o94tpusfke/f,fkku5oy2y0vab4p6vn4pu4ayivf/f,fkmet4xn78kb8qel8sfp1idl2g/f"
expect "ipd constraints" "$(src darp_admin ipd "$con_sql")" "$want_con"
expect "ipd_restore constraints" "$(tgt darp_admin ipd_restore "$con_sql")" "$want_con"
condef_sql="select conname||' => '||pg_get_constraintdef(oid) from pg_constraint where connamespace='public'::regnamespace and contype in ('c','f') order by conname collate \"C\""
want_condef="activity_audit_activity_type_check => CHECK (((activity_type)::text = ANY ((ARRAY['CREATE'::character varying, 'UPDATE'::character varying, 'DELETE'::character varying])::text[])))
activity_audit_change_audit_id_fkey => FOREIGN KEY (audit_id) REFERENCES activity_audit(id)
activity_audit_operation_status_check => CHECK (((operation_status)::text = ANY ((ARRAY['SUCCESS'::character varying, 'FAILED'::character varying, 'PARTIAL'::character varying])::text[])))
fk7axipbvpftax2o7o94tpusfke => FOREIGN KEY (discount_transaction_id) REFERENCES discount_transaction(id)
fkku5oy2y0vab4p6vn4pu4ayivf => FOREIGN KEY (sales_order_item_id) REFERENCES sales_order_item(id)
fkmet4xn78kb8qel8sfp1idl2g => FOREIGN KEY (return_order_item_id) REFERENCES return_order_item(id)"
expect "ipd CHECK and FOREIGN KEY definitions" "$(src darp_admin ipd "$condef_sql")" "$want_condef"
expect "ipd_restore CHECK and FOREIGN KEY definitions" "$(tgt darp_admin ipd_restore "$condef_sql")" "$want_condef"

echo "== ipd seed (plan 5.3; counts only, no row data printed)"
dit_rows="${SEED_DIT_ROWS:-$(tr -d '\r' < .env | sed -n 's/^SEED_DIT_ROWS=//p' | head -1)}"; dit_rows="${dit_rows:-2000000}"
expect "activity_audit rows" "$(src darp_admin ipd 'select count(*) from activity_audit')" 200000
expect "edge rows (entity_name like EDGE-%)" "$(src darp_admin ipd "select count(*) from activity_audit where entity_name like 'EDGE-%'")" 50
expect "activity_audit_change rows (0.45 per audit row)" "$(src darp_admin ipd 'select count(*) from activity_audit_change')" 90000
expect "activity_audit_change orphans" "$(src darp_admin ipd 'select count(*) from activity_audit_change c left join activity_audit a on a.id=c.audit_id where a.id is null')" 0
expect "discount_item_transaction rows (SEED_DIT_ROWS)" "$(src darp_admin ipd 'select count(*) from discount_item_transaction')" "$dit_rows"
expect "activity_audit business 11 / 21 / null" "$(src darp_admin ipd "select count(*) filter (where customer_business_id=11)||'/'||count(*) filter (where customer_business_id=21)||'/'||count(*) filter (where customer_business_id is null and customer_id is null) from activity_audit")" "140000/58000/2000"
expect "activity_audit status SUCCESS/FAILED/PARTIAL" "$(src darp_admin ipd "select count(*) filter (where operation_status='SUCCESS')||'/'||count(*) filter (where operation_status='FAILED')||'/'||count(*) filter (where operation_status='PARTIAL') from activity_audit")" "180000/16000/4000"
expect "activity_audit site null rows" "$(src darp_admin ipd 'select count(*) from activity_audit where site_id is null')" 36000
expect "activity_audit sites for business 11 are 111/112/113 only" "$(src darp_admin ipd "select string_agg(distinct site_id::text,',') from activity_audit where customer_business_id=11")" "111,112,113"
expect "activity_audit sites for business 21 are 211 only" "$(src darp_admin ipd "select string_agg(distinct site_id::text,',') from activity_audit where customer_business_id=21")" "211"
expect "activity_audit timestamps cover about 24 months (min 23-25 months back, none in the future)" "$(src darp_admin ipd "select (min(activity_timestamp) >= timezone('UTC', now())-interval '25 months' and min(activity_timestamp) <= timezone('UTC', now())-interval '23 months' and max(activity_timestamp) <= timezone('UTC', now()))::text from activity_audit")" true
expect "edge rows k38-44: microsecond timestamps (ids 199988-199994)" "$(src darp_admin ipd "select count(*) from activity_audit where id between 199988 and 199994 and extract(microseconds from activity_timestamp)::bigint % 1000000 % 1000 <> 0")" 7
expect "no other edge row has sub-millisecond digits" "$(src darp_admin ipd "select count(*) from activity_audit where entity_name like 'EDGE-%' and id not between 199988 and 199994 and extract(microseconds from activity_timestamp)::bigint % 1000000 % 1000 <> 0")" 0
expect "edge rows k45-50: exact midnight timestamps (ids 199995-200000)" "$(src darp_admin ipd "select count(*) from activity_audit where id between 199995 and 200000 and activity_timestamp = date_trunc('day',activity_timestamp)")" 6
expect "edge rows: one 1 MB request_body" "$(src darp_admin ipd "select count(*) from activity_audit where length(request_body) = 1048576")" 1
for col in comments error_message request_params; do
  expect "edge rows: empty string vs null ($col)" "$(src darp_admin ipd "select count(*) filter (where $col = '' and id between 199981 and 199983)||'/'||count(*) filter (where $col is null and id between 199981 and 199986) from activity_audit where entity_name like 'EDGE-%'")" "3/3"
done
expect "edge rows: Arabic, Devanagari, emoji in patient_display_name" "$(src darp_admin ipd "select count(*) filter (where patient_display_name ~ '[\u0600-\u06FF]')||'/'||count(*) filter (where patient_display_name ~ '[\u0900-\u097F]')||'/'||count(*) filter (where patient_display_name ~ '[\U0001F300-\U0001FAFF]') from activity_audit where entity_name like 'EDGE-%'")" "10/10/10"
expect "discount_item_transaction: exactly one of sales/return item set" "$(src darp_admin ipd 'select count(*) from discount_item_transaction where (sales_order_item_id is null) = (return_order_item_id is null)')" 0
expect "discount_item_transaction: created_date covers about 24 months" "$(src darp_admin ipd "select (min(created_date) >= timezone('UTC', now())-interval '25 months' and min(created_date) <= timezone('UTC', now())-interval '23 months' and max(created_date) <= timezone('UTC', now()))::text from discount_item_transaction")" true
expect "discount_item_transaction: scope columns populated" "$(src darp_admin ipd 'select count(*) from discount_item_transaction where customer_business_id is null or customer_id is null or site_id is null')" 0
expect "activity_audit id sequence is past the max id" "$(src darp_admin ipd "select (last_value >= (select max(id) from activity_audit))::text from activity_audit_id_seq")" true
expect "parent rows discount_transaction/sales_order_item/return_order_item" "$(src darp_admin ipd "select (select count(*) from discount_transaction)||'/'||(select count(*) from sales_order_item)||'/'||(select count(*) from return_order_item)")" "200000/100000/100000"
expect "activity_audit activity_type CREATE/UPDATE/DELETE" "$(src darp_admin ipd "select count(*) filter (where activity_type='CREATE')||'/'||count(*) filter (where activity_type='UPDATE')||'/'||count(*) filter (where activity_type='DELETE') from activity_audit")" "66666/66667/66667"
expect "activity_audit customer_id follows business (11->1, 21->2)" "$(src darp_admin ipd "select count(*) from activity_audit where (customer_business_id=11 and customer_id<>1) or (customer_business_id=21 and customer_id<>2) or (customer_business_id is null and customer_id is not null)")" 0
expect "activity_audit rows whose change_count differs from their child count" "$(src darp_admin ipd "select count(*) from activity_audit a where a.change_count <> (select count(*) from activity_audit_change c where c.audit_id=a.id)")" 0
expect "activity_audit_change redacted rows" "$(src darp_admin ipd 'select count(*) from activity_audit_change where redacted')" 2000
expect "activity_audit: 45-55% of rows older than 12 months (spread, not clustered)" "$(src darp_admin ipd "select (count(*) filter (where activity_timestamp < timezone('UTC', now()) - interval '12 months') between 90000 and 110000)::text from activity_audit")" true
if [ "$dit_rows" = "2000000" ]; then
  expect "discount_item_transaction business 11 / 21" "$(src darp_admin ipd "select count(*) filter (where customer_business_id=11 and customer_id=1 and site_id between 111 and 113)||'/'||count(*) filter (where customer_business_id=21 and customer_id=2 and site_id=211) from discount_item_transaction")" "1400000/600000"
  expect "discount_item_transaction sales vs return item rows" "$(src darp_admin ipd 'select count(*) filter (where sales_order_item_id is not null)||'"'"'/'"'"'||count(*) filter (where return_order_item_id is not null) from discount_item_transaction')" "1800000/200000"
  expect "discount_item_transaction active rows" "$(src darp_admin ipd 'select count(*) from discount_item_transaction where active')" 1800000
  expect "discount_item_transaction: 45-55% of rows older than 12 months" "$(src darp_admin ipd "select (count(*) filter (where created_date < timezone('UTC', now()) - interval '12 months') between 900000 and 1100000)::text from discount_item_transaction")" true
else
  echo "SKIP  discount_item_transaction mix checks (they hold the literals for 2000000 rows; SEED_DIT_ROWS is $dit_rows)"
fi
expect "all five ipd sequences equal max(id) and are called" "$(src darp_admin ipd "select (select last_value||'/'||is_called from activity_audit_id_seq)||' '||(select last_value||'/'||is_called from activity_audit_change_id_seq)||' '||(select last_value||'/'||is_called from discount_transaction_id_seq)||' '||(select last_value||'/'||is_called from sales_order_item_id_seq)||' '||(select last_value||'/'||is_called from return_order_item_id_seq)")" "200000/true 90000/true 200000/true 100000/true 100000/true"
expect "ipd_restore has no rows in any table" "$(tgt darp_admin ipd_restore "select (select count(*) from activity_audit)+(select count(*) from activity_audit_change)+(select count(*) from discount_item_transaction)+(select count(*) from discount_transaction)+(select count(*) from sales_order_item)+(select count(*) from return_order_item)")" 0
expect "ipd_restore audit sequences start at 1 (uncalled)" "$(tgt darp_admin ipd_restore "select (select last_value||'/'||is_called from activity_audit_id_seq)||' '||(select last_value||'/'||is_called from activity_audit_change_id_seq)")" "1/false 1/false"

echo "== permissions"
out="$(src darp_reader core "insert into customer values (99,'x',true)")"; [[ "$out" == *"permission denied"* ]] && ok "darp_reader INSERT denied on core" || bad "darp_reader INSERT on core: $out"
out="$(src darp_reader ipd "insert into discount_transaction default values")"; [[ "$out" == *"permission denied"* ]] && ok "darp_reader INSERT denied on ipd" || bad "darp_reader INSERT on ipd: $out"
expect "darp_reader can SELECT core.customer" "$(src darp_reader core 'select count(*) from customer')" 2
expect "darp_writer_test has INSERT on ipd" "$(src darp_writer_test ipd "select has_table_privilege('discount_transaction','INSERT')")" t
expect "darp_writer_test has no SELECT on ipd" "$(src darp_writer_test ipd "select has_table_privilege('discount_transaction','SELECT')")" f
out="$(src darp_writer_test core 'select 1')"; [[ "$out" == *"permission denied"* ]] && ok "darp_writer_test cannot connect to core" || bad "darp_writer_test on core: $out"
expect "darp_restorer has INSERT on ipd_restore" "$(tgt darp_restorer ipd_restore "select has_table_privilege('discount_transaction','INSERT')")" t
expect "darp_restorer has sequence USAGE" "$(tgt darp_restorer ipd_restore "select has_sequence_privilege('discount_transaction_id_seq','USAGE')")" t
expect "darp_reader has SELECT on the three real ipd tables" "$(src darp_reader ipd "select bool_and(has_table_privilege(t,'SELECT'))::text from unnest(array['activity_audit','activity_audit_change','discount_item_transaction']) t")" true
expect "darp_reader has no INSERT on the three real ipd tables" "$(src darp_reader ipd "select bool_or(has_table_privilege(t,'INSERT'))::text from unnest(array['activity_audit','activity_audit_change','discount_item_transaction']) t")" false
expect "darp_writer_test has INSERT but no SELECT on the three real ipd tables" "$(src darp_writer_test ipd "select bool_and(has_table_privilege(t,'INSERT'))::text||'/'||bool_or(has_table_privilege(t,'SELECT'))::text from unnest(array['activity_audit','activity_audit_change','discount_item_transaction']) t")" true/false
expect "darp_writer_test has sequence USAGE on the new sequences" "$(src darp_writer_test ipd "select (has_sequence_privilege('activity_audit_id_seq','USAGE') and has_sequence_privilege('activity_audit_change_id_seq','USAGE'))::text")" true
expect "darp_reader has no UPDATE/DELETE on the three real ipd tables" "$(src darp_reader ipd "select bool_or(has_table_privilege(t,'UPDATE') or has_table_privilege(t,'DELETE'))::text from unnest(array['activity_audit','activity_audit_change','discount_item_transaction']) t")" false
expect "darp_restorer has SELECT+INSERT on the three real ipd_restore tables" "$(tgt darp_restorer ipd_restore "select bool_and(has_table_privilege(t,'INSERT') and has_table_privilege(t,'SELECT'))::text from unnest(array['activity_audit','activity_audit_change','discount_item_transaction']) t")" true
expect "darp_restorer has sequence USAGE on the new sequences" "$(tgt darp_restorer ipd_restore "select (has_sequence_privilege('activity_audit_id_seq','USAGE') and has_sequence_privilege('activity_audit_change_id_seq','USAGE'))::text")" true
out="$(docker exec -i darp-source-pg psql -q -tA -h 127.0.0.1 -U darp_admin -d postgres -c 'select 1' 2>&1)"; [[ "$out" == *"pg_hba.conf rejects"* || "$out" == *"no password supplied"* || "$out" == *"rejects connection"* ]] && ok "darp_admin refused over TCP" || bad "darp_admin over TCP: $out"
expect "meta database" "$(docker exec -i darp-meta-pg psql -q -tA -U darp -d darp -c 'select current_database()')" darp

echo "== mongo (plan 5.4, 5.5)"
docker exec -i -e LOCAL_MONGO_PASSWORD darp-mongo mongosh --port 57017 --quiet --file /fixtures/mongo/90-check.js 2>&1 | sed 's/^/      /'
if [ "$fail" -eq 0 ]; then echo "check-fixtures: all postgres checks passed (read the mongo lines above)"; else echo "check-fixtures: FAILED"; fi
exit "$fail"
