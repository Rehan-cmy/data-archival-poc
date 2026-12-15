-- DB ipd and ipd_restore (same DDL, plan 5.3). Schema is `public`, as in the v2qa catalog metadata.
-- The three small parents exist as `id bigint PK` only (plan 5.3). The three real tables follow
-- fixtures/ipd-column-metadata.md exactly: columns, order, types, nullability, defaults, indexes, constraints.
-- bigserial gives id DEFAULT nextval('<table>_id_seq') with the sequence owned by the column.
CREATE TABLE IF NOT EXISTS discount_transaction (id bigserial PRIMARY KEY);
CREATE TABLE IF NOT EXISTS sales_order_item     (id bigserial PRIMARY KEY);
CREATE TABLE IF NOT EXISTS return_order_item    (id bigserial PRIMARY KEY);

-- ASSUMPTION (confirm with the plan's author): the metadata shows no default on activity_audit.id (is_identity was not
-- queried); plan 5.3 says "id bigint PK with sequence", so the fixture uses bigserial (owned sequence).
CREATE TABLE IF NOT EXISTS activity_audit (
    id                    bigserial PRIMARY KEY,
    activity_timestamp    timestamp without time zone NOT NULL,
    activity_type         varchar(20)  NOT NULL,
    affected_rows         integer,
    changed_fields        text,
    comments              text,
    entity_id             bigint,
    entity_name           varchar(255),
    entity_type           varchar(100) NOT NULL,
    error_message         text,
    execution_time_ms     bigint,
    http_method           varchar(10)  NOT NULL,
    ip_address            varchar(45),
    module_name           varchar(100) NOT NULL,
    new_value             text,
    old_value             text,
    operation_status      varchar(20)  NOT NULL,
    request_body          text,
    request_params        text,
    request_uri           text         NOT NULL,
    session_id            varchar(255),
    user_agent            text,
    user_full_name        varchar(255),
    user_id               bigint       NOT NULL,
    user_role             varchar(50),
    username              varchar(100) NOT NULL,
    customer_business_id  bigint,
    customer_id           bigint,
    site_id               bigint,
    encounter_id          bigint,
    action                varchar(60),
    correlation_id        varchar(64),
    actor_type            varchar(10),
    patient_scope         varchar(10),
    patient_id            bigint,
    core_patient_id       bigint,
    patient_mpi           varchar(50),
    patient_display_name  varchar(255),
    admission_id          bigint,
    change_count          integer,
    schema_version        integer,
    CONSTRAINT activity_audit_activity_type_check
        CHECK (activity_type IN ('CREATE', 'UPDATE', 'DELETE')),
    CONSTRAINT activity_audit_operation_status_check
        CHECK (operation_status IN ('SUCCESS', 'FAILED', 'PARTIAL'))
);
CREATE INDEX IF NOT EXISTS idx_activity_audit_correlation
    ON activity_audit (correlation_id) WHERE correlation_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_activity_audit_encounter_audit_log
    ON activity_audit (customer_business_id, encounter_id, activity_timestamp DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_activity_audit_entity_ts
    ON activity_audit (customer_business_id, entity_type, entity_id, activity_timestamp DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_activity_audit_patient_ts
    ON activity_audit (customer_business_id, core_patient_id, activity_timestamp DESC, id DESC)
    WHERE core_patient_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_activity_audit_tenant_ts
    ON activity_audit (customer_business_id, activity_timestamp DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_activity_audit_update_price_site_ts
    ON activity_audit (site_id, activity_timestamp) WHERE entity_type = 'UPDATE-PRICE';
CREATE INDEX IF NOT EXISTS idx_activity_audit_user_ts
    ON activity_audit (customer_business_id, user_id, activity_timestamp DESC, id DESC);

CREATE TABLE IF NOT EXISTS activity_audit_change (
    id            bigserial PRIMARY KEY,
    audit_id      bigint       NOT NULL,
    entity_type   varchar(100) NOT NULL,
    entity_id     bigint,
    field_path    varchar(255) NOT NULL,
    label         varchar(150),
    value_type    varchar(20)  NOT NULL,
    old_value     text,
    new_value     text,
    old_display   varchar(500),
    new_display   varchar(500),
    change_kind   varchar(10)  NOT NULL,
    redacted      boolean      NOT NULL DEFAULT false,
    CONSTRAINT activity_audit_change_audit_id_fkey FOREIGN KEY (audit_id) REFERENCES activity_audit (id)
);
CREATE INDEX IF NOT EXISTS idx_activity_audit_change_audit_id ON activity_audit_change (audit_id);

-- The metadata shows NO default on discount_item_transaction.id, so none is given here (plan 5.3 says every id has a
-- sequence default; the metadata file wins for this table). Seed rows get explicit ids.
CREATE TABLE IF NOT EXISTS discount_item_transaction (
    id                                          bigint PRIMARY KEY,
    comments                                    text,
    discount_amount                             bigint,
    discount_amount_currency                    varchar(255),
    discount_amount_fraction_digits             integer,
    discount_applied_on_amount                  bigint,
    discount_applied_on_amount_currency         varchar(255),
    discount_applied_on_amount_fraction_digits  integer,
    customer_business_id                        bigint,
    customer_id                                 bigint,
    site_id                                     bigint,
    active                                      boolean,
    created_by                                  bigint,
    created_date                                timestamp without time zone,
    created_user                                varchar(255),
    last_modified_by                            bigint,
    last_modified_date                          timestamp without time zone,
    percentage                                  real,
    discount_transaction_id                     bigint,
    return_order_item_id                        bigint,
    sales_order_item_id                         bigint,
    op_discount_item_transaction_id             bigint,
    CONSTRAINT fk7axipbvpftax2o7o94tpusfke FOREIGN KEY (discount_transaction_id) REFERENCES discount_transaction (id),
    CONSTRAINT fkku5oy2y0vab4p6vn4pu4ayivf FOREIGN KEY (sales_order_item_id)     REFERENCES sales_order_item (id),
    CONSTRAINT fkmet4xn78kb8qel8sfp1idl2g  FOREIGN KEY (return_order_item_id)    REFERENCES return_order_item (id)
);
CREATE INDEX IF NOT EXISTS idx_discount_item_transaction_sales_order_item_id
    ON discount_item_transaction (sales_order_item_id, active);
-- The next two indexes are duplicates in the real catalog (same definition). Kept as they are on purpose.
CREATE INDEX IF NOT EXISTS idx_dit_soi
    ON discount_item_transaction (sales_order_item_id) WHERE active = true;
CREATE INDEX IF NOT EXISTS idx_dit_soi_id_active
    ON discount_item_transaction (sales_order_item_id) WHERE active = true;
