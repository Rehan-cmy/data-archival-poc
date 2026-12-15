package com.lifetrenz.darp.catalog;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** API shapes for the catalog (plan T05). Definitions carry names and types only, never record content. */
public final class CatalogViews {

    private CatalogViews() {
    }

    public record AvailableView(String schemaName, String name, Long estimatedRows, boolean registered, Long objectId) {
    }

    public record ObjectView(long id, long databaseId, long environmentId, String databaseName, String schemaName,
                             String objectName, String kind, String keyColumn, int currentVersion,
                             String fingerprint, Instant createdAt, Instant updatedAt) {
    }

    public record RelationView(long id, long parentObjectId, String parentName, long childObjectId, String childName,
                               String constraintName, List<String> childColumns, List<String> parentColumns) {
    }

    public record ObjectDetailView(ObjectView object, List<RelationView> relations) {
    }

    public record SchemaView(long objectId, int version, String fingerprint, Instant capturedAt,
                             Map<String, Object> definition, Map<String, Object> stats) {
    }

    /** changed=false means the fingerprint matched and no new version was written. */
    public record RefreshView(ObjectView object, boolean changed, int previousVersion) {
    }

    public record RegisterRequest(Long databaseId, String objectName) {
    }
}
