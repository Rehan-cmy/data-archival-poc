package com.lifetrenz.darp.archive;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.lifetrenz.darp.eligibility.DateFieldType;
import com.lifetrenz.darp.eligibility.Operator;
import com.lifetrenz.darp.eligibility.Ownership;
import com.lifetrenz.darp.eligibility.Retention;
import com.lifetrenz.darp.eligibility.Scope;
import java.time.Instant;
import java.util.List;

/** API shapes for archive configurations and the preview (plan T07). No record content, only rule values. */
public final class ArchiveViews {

    private ArchiveViews() {
    }

    public enum ScheduleType { DAILY, WEEKLY, MONTHLY, CRON }

    public enum Status { DRAFT, ACTIVE, INACTIVE }

    /** {@code storedZone}: the zone a zone-less timestamp column is written in; never guessed. */
    public record DateFieldSpec(String name, DateFieldType type, String storedZone) {
    }

    /** DATE, TIMESTAMP and INSTANT values are ISO strings. */
    public record ConditionSpec(String field, Operator operator,
                                @JsonDeserialize(contentUsing = ExactValueDeserializer.class) List<Object> values) {
    }

    /** The rule of one version, stored as it is in {@code archive_config_version.definition}. */
    public record RuleSpec(Scope scope, Ownership ownership, DateFieldSpec dateField, Retention retention,
                           String cutoffZone, Instant windowLowerBound, List<ConditionSpec> conditions) {
    }

    /** Stored only: next run times are computed by the scheduler (T14). */
    public record ScheduleSpec(ScheduleType type, String zone) {
    }

    /** Create, or replace the draft (environmentId and dataObjectId cannot change and may then be left out). */
    public record ConfigRequest(Long environmentId, String name, Long dataObjectId, Long storageLocationId,
                                Scope scope, Ownership ownership, DateFieldSpec dateField, Retention retention,
                                String cutoffZone, Instant windowLowerBound, List<ConditionSpec> conditions,
                                ScheduleSpec schedule, String subFolder) {
        RuleSpec rule() {
            return new RuleSpec(scope, ownership, dateField, retention, cutoffZone, windowLowerBound,
                    conditions == null ? List.of() : conditions);
        }
    }

    /** The draft the caller saw: its version number and updatedAt. Activation answers 409 if it has changed. */
    public record ActivateRequest(Integer version, Instant updatedAt) {
    }

    public record ScheduleRequest(Boolean enabled, ScheduleType type, String zone) {
    }

    public record HoldRequest(Boolean onHold, String reason) {
    }

    public record ScheduleView(boolean enabled, ScheduleType type, String zone) {
    }

    public record VersionView(int version, Status status, long storageLocationId, RuleSpec rule, int schemaVersion,
                              List<String> warnings, Instant createdAt, Instant updatedAt, Instant activatedAt,
                              String subFolder) {
    }

    public record ConfigView(long id, long environmentId, String name, long dataObjectId, ScheduleView schedule,
                             boolean onHold, String holdReason, Instant createdAt, Instant updatedAt,
                             List<VersionView> versions) {
    }

    public record MonthCount(String month, long count) {
    }

    /**
     * {@code oldest}/{@code newest}: an ISO instant, or an ISO date for a DATE field; null when nothing is
     * eligible. {@code countsParentOnly}: every count and {@code estimatedBytes} cover the parent object only,
     * child objects are not included. {@code estimatedBytes} is null when the database has no size statistics.
     */
    public record PreviewView(long configId, int version, long eligible, long unresolvedScope, String oldest,
                              String newest, Long estimatedBytes, boolean countsParentOnly, String predicateText,
                              List<MonthCount> histogramByMonth, List<String> warnings) {
    }
}
