package com.lifetrenz.darp.org;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Pure unit tests (no Docker) for the change rules; expected numbers are written by hand, not recomputed. */
class OrgDiffTest {

    private static OrgRows.CustomerRow c(long id, String name, boolean active) {
        return new OrgRows.CustomerRow(id, name, active);
    }

    private static OrgDiff.Result<OrgRows.CustomerRow> diff(Map<Long, OrgRows.CustomerRow> existing, List<OrgRows.CustomerRow> incoming) {
        return OrgDiff.compute(existing, incoming, r -> c(r.id(), r.name(), false));
    }

    @Test
    void aNewRowThatIsInactiveInTheSourceIsStillInserted() {
        var r = diff(Map.of(), List.of(c(1, "A", false)));
        assertThat(r.inserts()).containsExactly(c(1, "A", false));
        assertThat(r.counts()).isEqualTo(new OrgViews.EntityCounts(1, 0, 0, 0, 0));
    }

    @Test
    void aDuplicateIdInTheSourceFailsInsteadOfPickingOne() {
        assertThatThrownBy(() -> diff(Map.of(), List.of(c(1, "A", true), c(1, "B", true))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("id 1 twice");
    }

    @Test
    void aRowMissingFromTheSourceIsDeactivatedNotDeleted() {
        var r = diff(Map.of(1L, c(1, "A", true)), List.of());
        assertThat(r.updates()).containsExactly(c(1, "A", false));
        assertThat(r.counts()).isEqualTo(new OrgViews.EntityCounts(0, 0, 1, 0, 0));
    }

    @Test
    void aMissingRowThatIsAlreadyInactiveIsUnchanged() {
        var r = diff(Map.of(1L, c(1, "A", false)), List.of());
        assertThat(r.updates()).isEmpty();
        assertThat(r.counts()).isEqualTo(new OrgViews.EntityCounts(0, 0, 0, 0, 1));
    }

    @Test
    void aReturningRowIsReactivatedAndASourceInactiveRowIsDeactivated() {
        var r = diff(Map.of(1L, c(1, "A", false), 2L, c(2, "B", true)), List.of(c(1, "A", true), c(2, "B", false)));
        assertThat(r.counts()).isEqualTo(new OrgViews.EntityCounts(0, 0, 1, 1, 0));
    }

    @Test
    void aChangedNameIsAnUpdateAndAnIdenticalRowIsUnchanged() {
        var r = diff(Map.of(1L, c(1, "A", true), 2L, c(2, "B", true)), List.of(c(1, "A2", true), c(2, "B", true)));
        assertThat(r.counts()).isEqualTo(new OrgViews.EntityCounts(0, 1, 0, 0, 1));
    }
}
