package com.lifetrenz.darp.archive;

import com.lifetrenz.darp.catalog.CatalogViews;
import com.lifetrenz.darp.eligibility.PredicateText;
import com.lifetrenz.darp.eligibility.ResolvedRule;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.ReadLimit;
import com.lifetrenz.darp.registry.SourceDeadline;
import com.lifetrenz.darp.registry.RegistryRepository;
import com.lifetrenz.darp.registry.ResolvedConnection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Preview of the latest version (the draft when there is one). Synchronous. Each query has a server-side
 * timeout, and the whole read has a deadline on top, so a silent network cannot hang the request.
 */
@Service
public class PreviewService {

    private static final int DEADLINE_GRACE_SECONDS = 5;

    private final ArchiveConfigService configs;
    private final ArchiveRepository repository;
    private final RuleFactory rules;
    private final int timeoutSeconds;
    private final Map<DatabaseType, PreviewReader> readers = new EnumMap<>(DatabaseType.class);
    private final SourceDeadline deadline;

    public PreviewService(ArchiveConfigService configs, ArchiveRepository repository, RuleFactory rules,
                          @Value("${darp.preview.timeout-seconds:30}") int timeoutSeconds, List<PreviewReader> readers,
                          SourceDeadline deadline) {
        if (timeoutSeconds < 1) {
            throw new IllegalArgumentException("darp.preview.timeout-seconds must be at least 1");
        }
        this.configs = configs;
        this.repository = repository;
        this.rules = rules;
        this.timeoutSeconds = timeoutSeconds;
        this.deadline = deadline;
        readers.forEach(r -> this.readers.put(r.type(), r));
    }

    public ArchiveViews.PreviewView preview(long configId) {
        ArchiveRepository.ConfigRow config = configs.require(configId);
        List<ArchiveRepository.VersionRow> versions = repository.versions(configId);
        ArchiveRepository.VersionRow version = versions.get(versions.size() - 1);
        CatalogViews.ObjectView object = configs.object(config);
        int schema = version.status() == ArchiveViews.Status.DRAFT ? object.currentVersion() : version.schemaVersion();
        // the customer is filled in and checked as create and PUT do: a draft saved before the rule still previews
        ArchiveViews.RuleSpec stored = configs.resolvedCustomer(config.environmentId(), version.rule());
        ResolvedRule rule = rules.resolve(configs.snapshot(object.id(), schema), stored);
        RegistryRepository.DatabaseRow db = configs.source(object);
        PreviewReader.Data data = read(readers.get(db.type()), configs.connect(db), rule);

        List<PreviewReader.Month> months = data.months();
        long eligible = months.stream().mapToLong(PreviewReader.Month::count).sum();
        Long bytes = data.averageRecordBytes() == null ? null : Math.round(data.averageRecordBytes() * eligible);
        return new ArchiveViews.PreviewView(configId, version.version(), eligible, data.unresolved(),
                months.isEmpty() ? null : String.valueOf(oldest(months)),
                months.isEmpty() ? null : String.valueOf(newest(months)),
                bytes, true, PredicateText.render(rule),
                months.stream().map(m -> new ArchiveViews.MonthCount(m.month(), m.count())).toList(),
                rules.warnings(rule));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object oldest(List<PreviewReader.Month> months) {
        return months.stream().map(m -> (Comparable) m.oldest()).min(Comparable::compareTo).orElseThrow();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object newest(List<PreviewReader.Month> months) {
        return months.stream().map(m -> (Comparable) m.newest()).max(Comparable::compareTo).orElseThrow();
    }

    private PreviewReader.Data read(PreviewReader reader, ResolvedConnection connection, ResolvedRule rule) {
        ReadLimit limit = new ReadLimit(timeoutSeconds);
        try {
            return deadline.call(limit, timeoutSeconds + DEADLINE_GRACE_SECONDS,
                    () -> reader.read(connection, rule, limit));
        } catch (SourceDeadline.Exceeded e) {
            throw new PreviewTimeoutException(timeoutSeconds);
        }
    }
}
