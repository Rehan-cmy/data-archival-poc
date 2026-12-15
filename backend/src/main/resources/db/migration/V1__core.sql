-- Registry of environments, database connections and storage locations (plan T03).
-- No secret column anywhere: passwords are resolved from the environment at connect time.

CREATE TABLE environment (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code       text        NOT NULL UNIQUE,
    name       text        NOT NULL,
    active     boolean     NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE database_conn (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    environment_id bigint      NOT NULL REFERENCES environment (id),
    name           text        NOT NULL,
    role           text        NOT NULL CHECK (role IN ('CORE_ORG', 'SOURCE', 'RESTORE_TARGET')),
    type           text        NOT NULL CHECK (type IN ('POSTGRESQL', 'MONGODB')),
    options        jsonb       NOT NULL DEFAULT '{}'::jsonb,
    active         boolean     NOT NULL DEFAULT true,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    UNIQUE (environment_id, name),
    CHECK (NOT (options ? 'password'))
);

CREATE TABLE storage_location (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name       text        NOT NULL UNIQUE,
    root       text        NOT NULL,
    active     boolean     NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
