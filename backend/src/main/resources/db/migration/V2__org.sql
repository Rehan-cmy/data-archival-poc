-- Organisation data synced from each environment's core DB (plan T04). No foreign keys between the org
-- tables on purpose: a business or site whose parent is missing in the source is stored and counted as an orphan.
-- Ids are scoped per environment. active = present in the last successful sync AND active in the source.

CREATE TABLE org_customer (
    environment_id bigint      NOT NULL REFERENCES environment (id),
    id             bigint      NOT NULL,
    name           text,
    active         boolean     NOT NULL,
    first_seen_at  timestamptz NOT NULL,
    updated_at     timestamptz NOT NULL,
    PRIMARY KEY (environment_id, id)
);

CREATE TABLE org_business (
    environment_id bigint      NOT NULL REFERENCES environment (id),
    id             bigint      NOT NULL,
    name           text,
    identifier     text,
    active         boolean     NOT NULL,
    customer_id    bigint,
    first_seen_at  timestamptz NOT NULL,
    updated_at     timestamptz NOT NULL,
    PRIMARY KEY (environment_id, id)
);

-- Only system_master rows with type_identifier = 'REGN'; name is name_en.
CREATE TABLE org_region (
    environment_id bigint      NOT NULL REFERENCES environment (id),
    id             bigint      NOT NULL,
    name           text,
    code           text,
    active         boolean     NOT NULL,
    first_seen_at  timestamptz NOT NULL,
    updated_at     timestamptz NOT NULL,
    PRIMARY KEY (environment_id, id)
);

-- time_zone is stored exactly as read: a string, never trimmed, validated or shifted.
CREATE TABLE org_site (
    environment_id     bigint      NOT NULL REFERENCES environment (id),
    id                 bigint      NOT NULL,
    name               text,
    aliasname          text,
    active             boolean     NOT NULL,
    business_id        bigint,
    region_id          bigint,
    time_zone          text,
    is_lab             boolean     NOT NULL,
    is_external_clinic boolean     NOT NULL,
    first_seen_at      timestamptz NOT NULL,
    updated_at         timestamptz NOT NULL,
    PRIMARY KEY (environment_id, id)
);

CREATE TABLE org_sync_run (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    environment_id bigint      NOT NULL REFERENCES environment (id),
    status         text        NOT NULL CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED')),
    started_at     timestamptz NOT NULL,
    finished_at    timestamptz,
    counts         jsonb,
    orphans        integer     NOT NULL DEFAULT 0,
    error          text
);

-- At most one running sync per environment: the second concurrent start violates this and becomes HTTP 409.
CREATE UNIQUE INDEX org_sync_run_one_running ON org_sync_run (environment_id) WHERE status = 'RUNNING';
CREATE INDEX org_sync_run_env_started ON org_sync_run (environment_id, started_at DESC, id DESC);
