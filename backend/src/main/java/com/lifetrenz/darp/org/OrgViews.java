package com.lifetrenz.darp.org;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** API read models for org sync. Tags are computed on read from stored values, never stored. */
public final class OrgViews {

    private OrgViews() {
    }

    public static final String NO_REGION = "NO_REGION";
    public static final String NO_TIME_ZONE = "NO_TIME_ZONE";
    public static final String INACTIVE = "INACTIVE";

    public record EntityCounts(int inserted, int updated, int deactivated, int reactivated, int unchanged) {
        public int changes() {
            return inserted + updated + deactivated + reactivated;
        }
    }

    public record RunView(long id, long environmentId, String status, Instant startedAt, Instant finishedAt,
                          Map<String, EntityCounts> counts, int totalChanges, int orphans, String error) {
    }

    public record SiteNode(long id, String name, String aliasname, boolean active, Long regionId, String regionName,
                           String timeZone, boolean isLab, boolean isExternalClinic, List<String> tags) {
    }

    public record BusinessNode(long id, String name, String identifier, boolean active, List<String> tags,
                               List<SiteNode> sites) {
    }

    public record CustomerNode(long id, String name, boolean active, List<String> tags, List<BusinessNode> businesses) {
    }

    public record TreeView(long environmentId, Instant lastSuccessfulSyncAt, List<CustomerNode> customers) {
    }
}
