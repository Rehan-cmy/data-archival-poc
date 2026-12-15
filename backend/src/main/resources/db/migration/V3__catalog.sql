-- Catalog of registered data objects and their schema snapshots (plan T05).
-- A snapshot's `definition` is exactly what the fingerprint is computed from; `stats` (row estimate, field
-- presence, sample size) is kept apart and never feeds the fingerprint. Table and column names used in later
-- SQL must come from `definition`, never from request input.

CREATE TABLE data_object (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    database_id     bigint      NOT NULL REFERENCES database_conn (id),
    -- '' for MongoDB; the PostgreSQL schema otherwise (stored so it can differ from 'public' later)
    schema_name     text        NOT NULL DEFAULT '',
    object_name     text        NOT NULL,
    kind            text        NOT NULL CHECK (kind IN ('POSTGRESQL_TABLE', 'MONGODB_COLLECTION')),
    -- single-column primary key (PostgreSQL) or '_id' (MongoDB)
    key_column      text        NOT NULL,
    current_version integer     NOT NULL DEFAULT 1,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (database_id, schema_name, object_name)
);

CREATE TABLE schema_snapshot (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    data_object_id bigint      NOT NULL REFERENCES data_object (id),
    version        integer     NOT NULL,
    fingerprint    text        NOT NULL CHECK (fingerprint ~ '^[0-9a-f]{64}$'),
    definition     jsonb       NOT NULL,
    stats          jsonb       NOT NULL DEFAULT '{}'::jsonb,
    captured_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (data_object_id, version)
);

-- Created only while both ends are registered; rebuilt for the database at register and at refresh.
CREATE TABLE object_relation (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    parent_object_id bigint NOT NULL REFERENCES data_object (id),
    child_object_id  bigint NOT NULL REFERENCES data_object (id),
    constraint_name  text   NOT NULL,
    child_columns    jsonb  NOT NULL,
    parent_columns   jsonb  NOT NULL,
    UNIQUE (child_object_id, constraint_name)
);
