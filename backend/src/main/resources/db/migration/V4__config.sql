-- Archive configurations (plan T07). The config row holds what may change at any time (schedule, hold); each
-- version holds the rule, and a version that has been activated can never be edited again (trigger below).

CREATE TABLE archive_config (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    environment_id   bigint      NOT NULL REFERENCES environment (id),
    name             text        NOT NULL,
    data_object_id   bigint      NOT NULL REFERENCES data_object (id),
    schedule_type    text        CHECK (schedule_type IN ('DAILY', 'WEEKLY', 'MONTHLY', 'CRON')),
    schedule_zone    text,
    schedule_enabled boolean     NOT NULL DEFAULT false,
    on_hold          boolean     NOT NULL DEFAULT false,
    created_at       timestamptz NOT NULL,
    updated_at       timestamptz NOT NULL,
    UNIQUE (environment_id, name),
    CHECK ((schedule_type IS NULL) = (schedule_zone IS NULL)),
    CHECK (NOT schedule_enabled OR schedule_type IS NOT NULL)
);

CREATE TABLE archive_config_version (
    id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    config_id           bigint      NOT NULL REFERENCES archive_config (id),
    version             integer     NOT NULL,
    status              text        NOT NULL CHECK (status IN ('DRAFT', 'ACTIVE', 'INACTIVE')),
    storage_location_id bigint      NOT NULL REFERENCES storage_location (id),
    definition          jsonb       NOT NULL,
    -- the catalog snapshot the rule was validated against (fixed at activation)
    schema_version      integer     NOT NULL,
    created_at          timestamptz NOT NULL,
    updated_at          timestamptz NOT NULL,
    activated_at        timestamptz,
    UNIQUE (config_id, version)
);

CREATE UNIQUE INDEX archive_config_one_draft ON archive_config_version (config_id) WHERE status = 'DRAFT';
CREATE UNIQUE INDEX archive_config_one_active ON archive_config_version (config_id) WHERE status = 'ACTIVE';

-- A version is inserted as a draft. An activated (ACTIVE or INACTIVE) version allows exactly one change: ACTIVE to
-- INACTIVE, nothing else with it. TRUNCATE is refused. Still open: the table's owner can disable these triggers, and
-- the schema_snapshot and data_object rows an activated version relies on are not protected.
CREATE FUNCTION archive_config_version_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status <> 'DRAFT' THEN
            RAISE EXCEPTION 'a version of configuration % must be inserted as a draft', NEW.config_id;
        END IF;
        RETURN NEW;
    END IF;
    IF OLD.status = 'DRAFT' THEN
        IF TG_OP = 'DELETE' THEN
            RETURN OLD;
        END IF;
        RETURN NEW;
    END IF;
    IF TG_OP = 'UPDATE' THEN
        IF OLD.status = 'ACTIVE' AND NEW.status = 'INACTIVE'
                AND to_jsonb(NEW) - 'status' - 'updated_at' = to_jsonb(OLD) - 'status' - 'updated_at' THEN
            RETURN NEW;
        END IF;
    END IF;
    RAISE EXCEPTION 'version % of configuration % was activated and cannot be changed', OLD.version, OLD.config_id;
END $$;

CREATE TRIGGER archive_config_version_immutable BEFORE INSERT OR UPDATE OR DELETE ON archive_config_version
    FOR EACH ROW EXECUTE FUNCTION archive_config_version_guard();

CREATE FUNCTION archive_config_version_no_truncate() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'archive_config_version cannot be truncated';
END $$;

CREATE TRIGGER archive_config_version_no_truncate BEFORE TRUNCATE ON archive_config_version
    FOR EACH STATEMENT EXECUTE FUNCTION archive_config_version_no_truncate();

-- The object of a configuration is fixed: its activated versions were validated against it.
CREATE FUNCTION archive_config_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.data_object_id <> OLD.data_object_id OR NEW.environment_id <> OLD.environment_id THEN
        RAISE EXCEPTION 'the object and environment of configuration % cannot be changed', OLD.id;
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER archive_config_fixed_object BEFORE UPDATE ON archive_config
    FOR EACH ROW EXECUTE FUNCTION archive_config_guard();
