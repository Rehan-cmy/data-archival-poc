# ipd-service column metadata (metadata only)

**Column metadata taken from a QA environment catalog, metadata only, no row data.** No connection details or credentials are stored here.

Fetched: 2026-12-15.

## Count check against plan.md §5.3

| Table | Expected | Found | Result |
|---|---|---|---|
| `activity_audit` | 41 | 41 | match |
| `activity_audit_change` | 13 | 13 | match |
| `discount_item_transaction` | 22 | 22 | match |

Each table exists in one schema only (`public`).

## activity_audit (41 columns)

| # | Column | Type | Nullable | Default |
|---|---|---|---|---|
| 1 | id | bigint | NO | none shown |
| 2 | activity_timestamp | timestamp without time zone | NO | none |
| 3 | activity_type | varchar(20) | NO | none |
| 4 | affected_rows | integer | YES | none |
| 5 | changed_fields | text | YES | none |
| 6 | comments | text | YES | none |
| 7 | entity_id | bigint | YES | none |
| 8 | entity_name | varchar(255) | YES | none |
| 9 | entity_type | varchar(100) | NO | none |
| 10 | error_message | text | YES | none |
| 11 | execution_time_ms | bigint | YES | none |
| 12 | http_method | varchar(10) | NO | none |
| 13 | ip_address | varchar(45) | YES | none |
| 14 | module_name | varchar(100) | NO | none |
| 15 | new_value | text | YES | none |
| 16 | old_value | text | YES | none |
| 17 | operation_status | varchar(20) | NO | none |
| 18 | request_body | text | YES | none |
| 19 | request_params | text | YES | none |
| 20 | request_uri | text | NO | none |
| 21 | session_id | varchar(255) | YES | none |
| 22 | user_agent | text | YES | none |
| 23 | user_full_name | varchar(255) | YES | none |
| 24 | user_id | bigint | NO | none |
| 25 | user_role | varchar(50) | YES | none |
| 26 | username | varchar(100) | NO | none |
| 27 | customer_business_id | bigint | YES | none |
| 28 | customer_id | bigint | YES | none |
| 29 | site_id | bigint | YES | none |
| 30 | encounter_id | bigint | YES | none |
| 31 | action | varchar(60) | YES | none |
| 32 | correlation_id | varchar(64) | YES | none |
| 33 | actor_type | varchar(10) | YES | none |
| 34 | patient_scope | varchar(10) | YES | none |
| 35 | patient_id | bigint | YES | none |
| 36 | core_patient_id | bigint | YES | none |
| 37 | patient_mpi | varchar(50) | YES | none |
| 38 | patient_display_name | varchar(255) | YES | none |
| 39 | admission_id | bigint | YES | none |
| 40 | change_count | integer | YES | none |
| 41 | schema_version | integer | YES | none |

Note: `id` has no `column_default` in the catalog. It may be an identity column or fed by a sequence set elsewhere. `is_identity` was not queried, so this is not confirmed.

### Indexes
| Name | Definition |
|---|---|
| activity_audit_pkey | UNIQUE btree (id) |
| idx_activity_audit_correlation | btree (correlation_id) WHERE correlation_id IS NOT NULL |
| idx_activity_audit_encounter_audit_log | btree (customer_business_id, encounter_id, activity_timestamp DESC, id DESC) |
| idx_activity_audit_entity_ts | btree (customer_business_id, entity_type, entity_id, activity_timestamp DESC, id DESC) |
| idx_activity_audit_patient_ts | btree (customer_business_id, core_patient_id, activity_timestamp DESC, id DESC) WHERE core_patient_id IS NOT NULL |
| idx_activity_audit_tenant_ts | btree (customer_business_id, activity_timestamp DESC, id DESC) |
| idx_activity_audit_update_price_site_ts | btree (site_id, activity_timestamp) WHERE entity_type = 'UPDATE-PRICE' |
| idx_activity_audit_user_ts | btree (customer_business_id, user_id, activity_timestamp DESC, id DESC) |

### Constraints
| Name | Type | Definition |
|---|---|---|
| activity_audit_pkey | PRIMARY KEY | (id) |
| activity_audit_activity_type_check | CHECK | activity_type in ('CREATE', 'UPDATE', 'DELETE') |
| activity_audit_operation_status_check | CHECK | operation_status in ('SUCCESS', 'FAILED', 'PARTIAL') |

## activity_audit_change (13 columns)

| # | Column | Type | Nullable | Default |
|---|---|---|---|---|
| 1 | id | bigint | NO | nextval('activity_audit_change_id_seq'::regclass) |
| 2 | audit_id | bigint | NO | none |
| 3 | entity_type | varchar(100) | NO | none |
| 4 | entity_id | bigint | YES | none |
| 5 | field_path | varchar(255) | NO | none |
| 6 | label | varchar(150) | YES | none |
| 7 | value_type | varchar(20) | NO | none |
| 8 | old_value | text | YES | none |
| 9 | new_value | text | YES | none |
| 10 | old_display | varchar(500) | YES | none |
| 11 | new_display | varchar(500) | YES | none |
| 12 | change_kind | varchar(10) | NO | none |
| 13 | redacted | boolean | NO | false |

### Indexes
| Name | Definition |
|---|---|
| activity_audit_change_pkey | UNIQUE btree (id) |
| idx_activity_audit_change_audit_id | btree (audit_id) |

### Constraints
| Name | Type | Definition |
|---|---|---|
| activity_audit_change_pkey | PRIMARY KEY | (id) |
| activity_audit_change_audit_id_fkey | FOREIGN KEY | (audit_id) REFERENCES activity_audit(id) |

## discount_item_transaction (22 columns)

| # | Column | Type | Nullable | Default |
|---|---|---|---|---|
| 1 | id | bigint | NO | none |
| 2 | comments | text | YES | none |
| 3 | discount_amount | bigint | YES | none |
| 4 | discount_amount_currency | varchar(255) | YES | none |
| 5 | discount_amount_fraction_digits | integer | YES | none |
| 6 | discount_applied_on_amount | bigint | YES | none |
| 7 | discount_applied_on_amount_currency | varchar(255) | YES | none |
| 8 | discount_applied_on_amount_fraction_digits | integer | YES | none |
| 9 | customer_business_id | bigint | YES | none |
| 10 | customer_id | bigint | YES | none |
| 11 | site_id | bigint | YES | none |
| 12 | active | boolean | YES | none |
| 13 | created_by | bigint | YES | none |
| 14 | created_date | timestamp without time zone | YES | none |
| 15 | created_user | varchar(255) | YES | none |
| 16 | last_modified_by | bigint | YES | none |
| 17 | last_modified_date | timestamp without time zone | YES | none |
| 18 | percentage | real | YES | none |
| 19 | discount_transaction_id | bigint | YES | none |
| 20 | return_order_item_id | bigint | YES | none |
| 21 | sales_order_item_id | bigint | YES | none |
| 22 | op_discount_item_transaction_id | bigint | YES | none |

### Indexes
| Name | Definition |
|---|---|
| discount_item_transaction_pkey | UNIQUE btree (id) |
| idx_discount_item_transaction_sales_order_item_id | btree (sales_order_item_id, active) |
| idx_dit_soi | btree (sales_order_item_id) WHERE active = true |
| idx_dit_soi_id_active | btree (sales_order_item_id) WHERE active = true (same definition as idx_dit_soi) |

### Constraints
| Name | Type | Definition |
|---|---|---|
| discount_item_transaction_pkey | PRIMARY KEY | (id) |
| fk7axipbvpftax2o7o94tpusfke | FOREIGN KEY | (discount_transaction_id) REFERENCES discount_transaction(id) |
| fkku5oy2y0vab4p6vn4pu4ayivf | FOREIGN KEY | (sales_order_item_id) REFERENCES sales_order_item(id) |
| fkmet4xn78kb8qel8sfp1idl2g | FOREIGN KEY | (return_order_item_id) REFERENCES return_order_item(id) |
