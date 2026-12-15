-- Synthetic seed for DB ipd (plan 5.3). Run once, inside ONE transaction (psql -1), with -v dit_rows=<n>.
-- Everything here is invented: no value comes from a real database. Distributions are deterministic arithmetic on the
-- row number, so the percentages in plan 5.3 are exact (and setseed(0.42) is set for any random() use).
-- Never run against ipd_restore (that database starts empty, plan 5.3).
SELECT setseed(0.42);

-- Parents of discount_item_transaction (plan 5.3: "id bigint PK only"). ASSUMPTION: 200,000 / 100,000 / 100,000 ids.
INSERT INTO discount_transaction (id) SELECT g FROM generate_series(1, 200000) g;
INSERT INTO sales_order_item     (id) SELECT g FROM generate_series(1, 100000) g;
INSERT INTO return_order_item    (id) SELECT g FROM generate_series(1, 100000) g;

-- activity_audit: 200,000 rows. The last 50 ids (199951..200000) are the edge rows, overwritten below;
-- they keep the distribution columns (business, site, status) of the rule so the percentages stay exact.
-- Timestamps: uniform-ish over the last 720 days (about 24 months), whole seconds.
INSERT INTO activity_audit (
    id, activity_timestamp, activity_type, affected_rows, changed_fields, comments, entity_id, entity_name, entity_type,
    error_message, execution_time_ms, http_method, ip_address, module_name, new_value, old_value, operation_status,
    request_body, request_params, request_uri, session_id, user_agent, user_full_name, user_id, user_role, username,
    customer_business_id, customer_id, site_id, encounter_id, action, correlation_id, actor_type, patient_scope,
    patient_id, core_patient_id, patient_mpi, patient_display_name, admission_id, change_count, schema_version)
SELECT
    i,
    date_trunc('second', now() AT TIME ZONE 'UTC') - ((i * 104729::bigint % 62208000) * interval '1 second'),
    (ARRAY['CREATE','UPDATE','DELETE'])[1 + i % 3],
    1 + i % 5,
    CASE WHEN i % 3 = 1 THEN 'status,price' END,
    CASE WHEN i % 10 = 0 THEN 'synthetic comment ' || i END,
    i % 5000 + 1,
    'Synthetic entity ' || (i % 5000 + 1),
    CASE WHEN i % 20 = 0 THEN 'UPDATE-PRICE' ELSE (ARRAY['PATIENT','INVOICE','ORDER','ADMISSION'])[1 + i % 4] END,
    CASE WHEN (i * 13) % 100 BETWEEN 90 AND 97 THEN 'synthetic failure ' || i END,
    5 + (i * 31) % 900,
    (ARRAY['POST','PUT','DELETE'])[1 + i % 3],
    '10.0.' || (i % 250) || '.' || (i % 200 + 1),
    (ARRAY['BILLING','PHARMACY','LAB','ADMISSION'])[1 + i % 4],
    CASE WHEN i % 3 = 1 THEN '{"synthetic":"new-' || i || '"}' END,
    CASE WHEN i % 3 = 1 THEN '{"synthetic":"old-' || i || '"}' END,
    CASE WHEN (i * 13) % 100 < 90 THEN 'SUCCESS' WHEN (i * 13) % 100 < 98 THEN 'FAILED' ELSE 'PARTIAL' END,
    CASE WHEN i % 10 < 7 THEN '{"synthetic":true,"seq":' || i || '}' END,
    CASE WHEN i % 4 = 0 THEN 'page=1&size=20' END,
    '/api/v1/synthetic/' || (i % 5000 + 1),
    'sess-' || md5(i::text),
    'SyntheticAgent/1.0',
    'Synthetic User ' || (i % 50 + 1),
    i % 50 + 1,
    (ARRAY['ADMIN','NURSE','DOCTOR'])[1 + i % 3],
    'synthetic.user' || (i % 50 + 1),
    CASE WHEN i % 100 < 70 THEN 11 WHEN i % 100 < 99 THEN 21 END,
    CASE WHEN i % 100 < 70 THEN 1 WHEN i % 100 < 99 THEN 2 END,
    CASE WHEN i % 100 = 99 OR (i * 37) % 100 < 17 THEN NULL
         WHEN i % 100 < 70 THEN 111 + i % 3
         ELSE 211 END,
    CASE WHEN i % 3 <> 0 THEN 100000 + i END,
    (ARRAY['CREATE_ENTITY','UPDATE_ENTITY','DELETE_ENTITY'])[1 + i % 3],
    CASE WHEN i % 5 <> 0 THEN md5('corr' || i) END,
    CASE WHEN i % 10 = 0 THEN 'SYSTEM' ELSE 'USER' END,
    CASE WHEN i % 2 = 0 THEN 'PATIENT' ELSE 'NONE' END,
    CASE WHEN i % 2 = 0 THEN 1000000 + i % 20000 END,
    CASE WHEN i % 2 = 0 THEN 5000000 + i % 20000 END,
    CASE WHEN i % 2 = 0 THEN 'MPI' || lpad((i % 20000)::text, 8, '0') END,
    CASE WHEN i % 2 = 0 THEN 'Synthetic Patient ' || (i % 20000) END,
    CASE WHEN i % 7 = 0 THEN 900000 + i % 3000 END,
    CASE WHEN (i * 7) % 100 < 45 THEN 1 ELSE 0 END,
    1
FROM generate_series(1, 200000) AS i;

-- Edge rows (50): ids 199951..200000, k = 1..50.
--   k 1-10 Arabic, 11-20 Devanagari, 21-30 emoji (patient_display_name only; every other column stays ASCII)
--   k 31-33 empty strings and k 34-36 NULL in comments / error_message / request_params
--   k 37 a 1 MB request_body; k 38-44 microsecond timestamps; k 45-50 exact-midnight timestamps
UPDATE activity_audit SET
    entity_name = 'EDGE-' || lpad(k::text, 2, '0'),
    patient_display_name = CASE
        WHEN k BETWEEN 1 AND 10  THEN U&'\0645\0631\064A\0636 \062A\062C\0631\064A\0628\064A ' || k
        WHEN k BETWEEN 11 AND 20 THEN U&'\092A\0930\0940\0915\094D\0937\0923 \0930\094B\0917\0940 ' || k
        WHEN k BETWEEN 21 AND 30 THEN 'Synthetic ' || U&'\+01F600\+01F3E5' || ' patient ' || k
        ELSE 'Synthetic Patient ' || k END,
    comments = CASE
        WHEN k BETWEEN 31 AND 33 THEN ''
        WHEN k BETWEEN 34 AND 36 THEN NULL
        ELSE 'synthetic edge row ' || k END,
    error_message = CASE WHEN k BETWEEN 31 AND 33 THEN '' WHEN k BETWEEN 34 AND 36 THEN NULL
                         ELSE error_message END,
    request_params = CASE WHEN k BETWEEN 31 AND 33 THEN '' WHEN k BETWEEN 34 AND 36 THEN NULL
                          ELSE request_params END,
    request_body = CASE
        WHEN k = 37 THEN '{"synthetic":"' || repeat('x', 1048576 - 16) || '"}'
        ELSE '{"synthetic":true,"edge":' || k || '}' END,
    activity_timestamp = CASE
        WHEN k BETWEEN 38 AND 44 THEN date_trunc('second', now() AT TIME ZONE 'UTC') - interval '100 days'
                                      + (123457 + k) * interval '1 microsecond'
        WHEN k BETWEEN 45 AND 50 THEN date_trunc('day', now() AT TIME ZONE 'UTC') - (k - 44) * interval '30 days'
        ELSE activity_timestamp END
FROM (SELECT id AS aid, id - 199950 AS k FROM activity_audit WHERE id BETWEEN 199951 AND 200000) e
WHERE id = e.aid;

-- activity_audit_change: one child for every audit row where (7 * id) % 100 < 45, i.e. exactly 0.45 per audit row.
INSERT INTO activity_audit_change (audit_id, entity_type, entity_id, field_path, label, value_type, old_value, new_value,
                                   old_display, new_display, change_kind, redacted)
SELECT a.id, a.entity_type, a.entity_id, 'field_' || (a.id % 7), 'Field ' || (a.id % 7), 'STRING',
       CASE WHEN a.id % 50 = 0 THEN NULL ELSE 'old-' || a.id END,
       CASE WHEN a.id % 50 = 0 THEN NULL ELSE 'new-' || a.id END,
       CASE WHEN a.id % 50 = 0 THEN '***' ELSE 'Old ' || a.id END,
       CASE WHEN a.id % 50 = 0 THEN '***' ELSE 'New ' || a.id END,
       (ARRAY['ADDED','MODIFIED','REMOVED'])[1 + a.id % 3],
       a.id % 50 = 0
FROM activity_audit a
WHERE (a.id * 7) % 100 < 45
ORDER BY a.id;

-- discount_item_transaction: :dit_rows rows (SEED_DIT_ROWS). Scope columns always populated. Exactly one of
-- sales_order_item_id / return_order_item_id is set (90% sales, 10% return). Money columns are integers (minor units).
INSERT INTO discount_item_transaction (
    id, comments, discount_amount, discount_amount_currency, discount_amount_fraction_digits,
    discount_applied_on_amount, discount_applied_on_amount_currency, discount_applied_on_amount_fraction_digits,
    customer_business_id, customer_id, site_id, active, created_by, created_date, created_user, last_modified_by,
    last_modified_date, percentage, discount_transaction_id, return_order_item_id, sales_order_item_id,
    op_discount_item_transaction_id)
SELECT
    d.i,
    CASE WHEN d.i % 20 = 0 THEN 'synthetic discount ' || d.i END,
    d.amount, 'AED', 2,
    d.amount * 10 + d.i % 100, 'AED', 2,
    d.biz,
    CASE WHEN d.biz = 11 THEN 1 ELSE 2 END,
    CASE WHEN d.biz = 11 THEN 111 + d.i % 3 ELSE 211 END,
    d.i % 10 <> 0,
    d.i % 50 + 1,
    d.created,
    'synthetic.user' || (d.i % 50 + 1),
    d.i % 50 + 1,
    LEAST(d.created + (d.i % 1000) * interval '1 minute', date_trunc('second', now() AT TIME ZONE 'UTC')),
    ((d.i % 30) + 1)::real / 2,
    1 + d.i % 200000,
    CASE WHEN d.i % 10 = 0 THEN 1 + d.i % 100000 END,
    CASE WHEN d.i % 10 <> 0 THEN 1 + d.i % 100000 END,
    NULL
FROM (SELECT i,
             500 + (i * 37::bigint) % 50000 AS amount,
             CASE WHEN i % 100 < 70 THEN 11 ELSE 21 END AS biz,
             date_trunc('second', now() AT TIME ZONE 'UTC') - ((i * 104729::bigint % 62208000) * interval '1 second') AS created
      FROM generate_series(1, :dit_rows) AS i) d;

-- Sequences follow the data, so the next id is max(id) + 1 (the restore database keeps its sequences at 1).
SELECT setval(pg_get_serial_sequence('activity_audit', 'id'),        (SELECT max(id) FROM activity_audit));
SELECT setval(pg_get_serial_sequence('activity_audit_change', 'id'), (SELECT max(id) FROM activity_audit_change));
SELECT setval(pg_get_serial_sequence('discount_transaction', 'id'),  (SELECT max(id) FROM discount_transaction));
SELECT setval(pg_get_serial_sequence('sales_order_item', 'id'),      (SELECT max(id) FROM sales_order_item));
SELECT setval(pg_get_serial_sequence('return_order_item', 'id'),     (SELECT max(id) FROM return_order_item));
ANALYZE;
