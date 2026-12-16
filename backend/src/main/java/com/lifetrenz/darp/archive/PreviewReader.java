package com.lifetrenz.darp.archive;

import com.lifetrenz.darp.eligibility.ResolvedRule;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ReadLimit;
import com.lifetrenz.darp.registry.ResolvedConnection;
import java.util.List;

/** Counts on one source, read-only, never returning record content. One implementation per database type. */
public interface PreviewReader {

    /** Eligible records of one month (in the cut-off zone); oldest/newest are Instant, or LocalDate for DATE. */
    record Month(String month, long count, Object oldest, Object newest) {
    }

    /** {@code averageRecordBytes} is null when the database has no size statistics. */
    record Data(List<Month> months, long unresolved, Double averageRecordBytes) {
    }

    DatabaseType type();

    /** @throws PreviewTimeoutException when a query passes the timeout */
    Data read(ResolvedConnection connection, ResolvedRule rule, ReadLimit limit);
}
