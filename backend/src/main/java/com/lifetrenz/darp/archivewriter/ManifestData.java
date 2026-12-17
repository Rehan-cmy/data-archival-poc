package com.lifetrenz.darp.archivewriter;

import java.time.Instant;
import java.util.List;

/**
 * Everything the manifest says (TDD 7.6) as plain values. There is no field for record content, a credential or a
 * connection string; {@link ManifestBuilder} also refuses values that look like one. {@code conditionsJson} is the
 * eligibility conditions of the configuration, as JSON text.
 */
public record ManifestData(String executionId, Instant createdAt, String environmentCode, Scope scope, Source source,
                           Config config, List<ObjectEntry> objects, Counts counts, Tool tool) {

    public record Party(long coreId, String name) {
    }

    /** {@code mode} is ALL_INCLUDING_UNASSIGNED, or SPECIFIC with the site's core id (SPECIFIC is an assumption). */
    public record Site(String mode, Long coreId) {
        public static Site allIncludingUnassigned() {
            return new Site("ALL_INCLUDING_UNASSIGNED", null);
        }

        public static Site specific(long coreId) {
            return new Site("SPECIFIC", coreId);
        }
    }

    public record Scope(Party customer, Party business, Site site, List<Long> regionIds) {
    }

    /** {@code dbType} is POSTGRESQL or MONGODB; {@code object} is for example public.activity_audit (the real name). */
    public record Source(String service, String dbType, String database, String object, String identity,
                         String schemaFingerprint) {
    }

    public record Config(String configId, int version, String dateField, Instant windowLower, Instant cutoff,
                         String cutoffTimeZone, String conditionsJson) {
    }

    /** {@code role} is MAIN or CHILD; a child names its {@code parent} and the foreign key column {@code fk}. */
    public record ObjectEntry(String name, String role, String parent, String fk, List<PartInfo> parts) {
    }

    public record Counts(long eligible, long extracted, long unresolvedScopeExcluded) {
    }

    public record Tool(String name, String version) {
    }
}
