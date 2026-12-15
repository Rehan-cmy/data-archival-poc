package com.lifetrenz.darp.org;

/** Org rows as read from the core DB and as stored in the metadata DB (same shape; equals() drives change detection). */
public final class OrgRows {

    private OrgRows() {
    }

    public interface Row {
        long id();

        boolean active();
    }

    public record CustomerRow(long id, String name, boolean active) implements Row {
    }

    public record BusinessRow(long id, String name, String identifier, boolean active, Long customerId) implements Row {
    }

    /** A region master row (type REGN); name is the English name. */
    public record RegionRow(long id, String name, String code, boolean active) implements Row {
    }

    /** time_zone is kept exactly as read (a string, never trimmed, validated or shifted). */
    public record SiteRow(long id, String name, String aliasname, boolean active, Long businessId, Long regionId,
                          String timeZone, boolean isLab, boolean isExternalClinic) implements Row {
    }
}
