package com.lifetrenz.darp.org;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Change detection for one org entity. Records compare by value, so "unchanged" means every stored column
 * (including active) equals what the source now says. Rows missing from the source are deactivated, never deleted.
 */
final class OrgDiff {

    private OrgDiff() {
    }

    record Result<T>(List<T> inserts, List<T> updates, OrgViews.EntityCounts counts) {
    }

    static <T extends OrgRows.Row> Result<T> compute(Map<Long, T> existing, List<T> incoming, UnaryOperator<T> deactivate) {
        List<T> inserts = new ArrayList<>();
        List<T> updates = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        int inserted = 0;
        int updated = 0;
        int deactivated = 0;
        int reactivated = 0;
        int unchanged = 0;
        for (T row : incoming) {
            if (!seen.add(row.id())) {
                throw new IllegalStateException("The source returned id " + row.id() + " twice");
            }
            T old = existing.get(row.id());
            if (old == null) {
                inserts.add(row);
                inserted++;
            } else if (old.equals(row)) {
                unchanged++;
            } else {
                updates.add(row);
                if (old.active() && !row.active()) {
                    deactivated++;
                } else if (!old.active() && row.active()) {
                    reactivated++;
                } else {
                    updated++;
                }
            }
        }
        for (T old : existing.values()) {
            if (seen.contains(old.id())) {
                continue;
            }
            if (old.active()) {
                updates.add(deactivate.apply(old));
                deactivated++;
            } else {
                unchanged++;
            }
        }
        return new Result<>(inserts, updates, new OrgViews.EntityCounts(inserted, updated, deactivated, reactivated, unchanged));
    }
}
