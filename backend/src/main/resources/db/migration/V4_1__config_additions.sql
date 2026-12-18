-- T07b (plan, thin slice C0). Adds the hold reason of a configuration and the sub-folder of a version.
-- The sub-folder is written when a version is created and never changed afterwards: the V4 guard refuses every
-- change to an activated version. The customer of a configuration stays in the rule (definition jsonb); no column.

ALTER TABLE archive_config ADD COLUMN hold_reason text;
ALTER TABLE archive_config ADD CONSTRAINT archive_config_hold_reason_needs_hold
    CHECK (hold_reason IS NULL OR on_hold);
ALTER TABLE archive_config ADD CONSTRAINT archive_config_hold_reason_length
    CHECK (hold_reason IS NULL OR length(hold_reason) <= 200);

-- The pattern and the 60-character limit are the same as ArchiveConfigService.subFolder: change both together.
ALTER TABLE archive_config_version ADD COLUMN sub_folder text;
ALTER TABLE archive_config_version ADD CONSTRAINT archive_config_version_sub_folder_form
    CHECK (sub_folder IS NULL
           OR (length(sub_folder) <= 60 AND sub_folder ~ '^[a-z0-9][a-z0-9._=-]*(/[a-z0-9][a-z0-9._=-]*)*$'));
