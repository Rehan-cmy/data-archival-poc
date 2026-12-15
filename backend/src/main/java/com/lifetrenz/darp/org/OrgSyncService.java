package com.lifetrenz.darp.org;

import com.lifetrenz.darp.registry.ConnectionResolver;
import com.lifetrenz.darp.registry.DatabaseRole;
import com.lifetrenz.darp.registry.FailureReasons;
import com.lifetrenz.darp.registry.NotFoundException;
import com.lifetrenz.darp.registry.Placeholders;
import com.lifetrenz.darp.registry.RegistryRepository;
import com.lifetrenz.darp.registry.ResolvedConnection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs one org sync: records a RUNNING run (one per environment, else 409), reads the core DB through the
 * {@link OrgSource}, applies every change in ONE transaction (all or nothing), then records the outcome.
 */
@Service
public class OrgSyncService {

    private record Applied(Map<String, OrgViews.EntityCounts> counts, int orphans) {
    }

    private final RegistryRepository registry;
    private final OrgRepository repo;
    private final ConnectionResolver resolver;
    private final OrgSource source;
    private final TransactionTemplate tx;
    private final Clock clock;

    public OrgSyncService(RegistryRepository registry, OrgRepository repo, ConnectionResolver resolver, OrgSource source,
                          TransactionTemplate tx, Clock clock) {
        this.registry = registry;
        this.repo = repo;
        this.resolver = resolver;
        this.source = source;
        this.tx = tx;
        this.clock = clock;
    }

    public OrgViews.RunView sync(long environmentId) {
        if (!registry.environmentExists(environmentId)) {
            throw new NotFoundException("Environment", environmentId);
        }
        var cores = registry.databasesOf(environmentId).stream()
                .filter(d -> d.role() == DatabaseRole.CORE_ORG && d.active()).toList();
        if (cores.isEmpty()) {
            throw new UnprocessableException("Environment " + environmentId + " has no active CORE_ORG connection");
        }
        if (cores.size() > 1) {
            throw new UnprocessableException("Environment " + environmentId + " has " + cores.size()
                    + " active CORE_ORG connections; exactly one is required");
        }
        long runId;
        try {
            runId = repo.startRun(environmentId, clock.instant());
        } catch (DuplicateKeyException e) {
            String running = repo.runningRunId(environmentId).map(id -> " (run " + id + ")").orElse("");
            throw new ConflictException("An org sync is already running for environment " + environmentId + running
                    + ". Wait for it to finish and try again.");
        }
        Applied applied;
        try {
            ResolvedConnection core = resolver.resolve(cores.get(0));
            OrgSnapshot snapshot = source.read(core);
            Instant now = clock.instant();
            applied = tx.execute(status -> apply(environmentId, snapshot, now));
        } catch (Throwable e) {
            // Throwable (not just RuntimeException) so an Error can never leave the run RUNNING, which would be a permanent 409.
            String text = errorText(e);
            try {
                repo.finishRun(runId, "FAILED", null, 0, text, clock.instant());
            } catch (RuntimeException closing) {
                // The metadata database is unreachable; startup recovery will close the run. Keep the original failure.
                e.addSuppressed(closing);
            }
            throw new OrgSyncFailedException(runId, text);
        }
        // The data is committed here. A bookkeeping failure below is NOT a data failure and must not say FAILED/nothing kept.
        repo.finishRun(runId, "SUCCEEDED", applied.counts(), applied.orphans(), null, clock.instant());
        return repo.run(runId).orElseThrow();
    }

    private Applied apply(long env, OrgSnapshot snap, Instant now) {
        var customers = OrgDiff.compute(repo.customers(env), snap.customers(),
                r -> new OrgRows.CustomerRow(r.id(), r.name(), false));
        var businesses = OrgDiff.compute(repo.businesses(env), snap.businesses(),
                r -> new OrgRows.BusinessRow(r.id(), r.name(), r.identifier(), false, r.customerId()));
        var regions = OrgDiff.compute(repo.regions(env), snap.regions(),
                r -> new OrgRows.RegionRow(r.id(), r.name(), r.code(), false));
        var sites = OrgDiff.compute(repo.sites(env), snap.sites(),
                r -> new OrgRows.SiteRow(r.id(), r.name(), r.aliasname(), false, r.businessId(), r.regionId(),
                        r.timeZone(), r.isLab(), r.isExternalClinic()));

        customers.inserts().forEach(r -> repo.insertCustomer(env, r, now));
        customers.updates().forEach(r -> repo.updateCustomer(env, r, now));
        businesses.inserts().forEach(r -> repo.insertBusiness(env, r, now));
        businesses.updates().forEach(r -> repo.updateBusiness(env, r, now));
        regions.inserts().forEach(r -> repo.insertRegion(env, r, now));
        regions.updates().forEach(r -> repo.updateRegion(env, r, now));
        sites.inserts().forEach(r -> repo.insertSite(env, r, now));
        sites.updates().forEach(r -> repo.updateSite(env, r, now));

        Set<Long> customerIds = new HashSet<>();
        snap.customers().forEach(c -> customerIds.add(c.id()));
        Set<Long> businessIds = new HashSet<>();
        snap.businesses().forEach(b -> businessIds.add(b.id()));
        long orphans = snap.businesses().stream().filter(b -> b.customerId() == null || !customerIds.contains(b.customerId())).count()
                + snap.sites().stream().filter(s -> s.businessId() == null || !businessIds.contains(s.businessId())).count();

        Map<String, OrgViews.EntityCounts> counts = new LinkedHashMap<>();
        counts.put("customers", customers.counts());
        counts.put("businesses", businesses.counts());
        counts.put("regions", regions.counts());
        counts.put("sites", sites.counts());
        return new Applied(counts, (int) orphans);
    }

    /** Short, secret-free text for a FAILED run. Driver messages are never copied. */
    static String errorText(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof Placeholders.MissingVariableException m) {
                return "environment variable " + m.variable() + " is not set";
            }
        }
        if (e instanceof DataAccessException || e instanceof org.springframework.transaction.TransactionException) {
            Throwable root = e;
            while (root.getCause() != null) {
                root = root.getCause();
            }
            String state = root instanceof SQLException sql && sql.getSQLState() != null ? " (SQLSTATE " + sql.getSQLState() + ")" : "";
            return "writing org data to the metadata database failed: " + root.getClass().getSimpleName() + state;
        }
        if (e instanceof IllegalStateException && e.getCause() instanceof SQLException) {
            return "reading the core database failed: " + FailureReasons.describe(e);
        }
        if (e instanceof IllegalStateException) {
            return e.getMessage();
        }
        return "org sync failed (" + e.getClass().getSimpleName() + ")";
    }
}
