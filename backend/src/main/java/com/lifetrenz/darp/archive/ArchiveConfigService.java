package com.lifetrenz.darp.archive;

import com.lifetrenz.darp.catalog.CanonicalJson;
import com.lifetrenz.darp.catalog.CatalogRepository;
import com.lifetrenz.darp.catalog.CatalogViews;
import com.lifetrenz.darp.catalog.ObjectSchema;
import com.lifetrenz.darp.catalog.SchemaIntrospector;
import com.lifetrenz.darp.catalog.SourceTimeoutException;
import com.lifetrenz.darp.eligibility.ResolvedRule;
import com.lifetrenz.darp.eligibility.Scope;
import com.lifetrenz.darp.org.ConflictException;
import com.lifetrenz.darp.org.OrgRepository;
import com.lifetrenz.darp.org.OrgRows;
import com.lifetrenz.darp.org.UnprocessableException;
import com.lifetrenz.darp.registry.ConnectionResolver;
import com.lifetrenz.darp.registry.ConnectionTestResult;
import com.lifetrenz.darp.registry.DatabaseRole;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.NotFoundException;
import com.lifetrenz.darp.registry.Placeholders;
import com.lifetrenz.darp.registry.ReadLimit;
import com.lifetrenz.darp.registry.RegistryRepository;
import com.lifetrenz.darp.registry.RegistryService;
import com.lifetrenz.darp.registry.ResolvedConnection;
import com.lifetrenz.darp.registry.SourceDeadline;
import java.time.Clock;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Configuration lifecycle: DRAFT to ACTIVE to INACTIVE, one draft and one active version at a time. Source
 * calls (activation checks) happen outside the metadata transaction.
 */
@Service
public class ArchiveConfigService {

    private static final int DEADLINE_GRACE_SECONDS = 5;

    private final ArchiveRepository repository;
    private final CatalogRepository catalog;
    private final RegistryRepository registry;
    private final RegistryService registryService;
    private final OrgRepository org;
    private final ConnectionResolver resolver;
    private final RuleFactory rules;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final SourceDeadline deadline;
    private final int activationTimeoutSeconds;
    private final Map<DatabaseType, SchemaIntrospector> introspectors = new EnumMap<>(DatabaseType.class);

    public ArchiveConfigService(ArchiveRepository repository, CatalogRepository catalog, RegistryRepository registry,
                                RegistryService registryService, OrgRepository org, ConnectionResolver resolver,
                                RuleFactory rules, TransactionTemplate tx, Clock clock,
                                List<SchemaIntrospector> introspectors, SourceDeadline deadline,
                                @Value("${darp.activation.timeout-seconds:30}") int activationTimeoutSeconds) {
        if (activationTimeoutSeconds < 1) {
            throw new IllegalArgumentException("darp.activation.timeout-seconds must be at least 1");
        }
        this.deadline = deadline;
        this.activationTimeoutSeconds = activationTimeoutSeconds;
        this.repository = repository;
        this.catalog = catalog;
        this.registry = registry;
        this.registryService = registryService;
        this.org = org;
        this.resolver = resolver;
        this.rules = rules;
        this.tx = tx;
        this.clock = clock;
        introspectors.forEach(i -> this.introspectors.put(i.type(), i));
    }

    public ArchiveViews.ConfigView create(ArchiveViews.ConfigRequest r) {
        if (r == null || r.environmentId() == null || r.dataObjectId() == null) {
            throw new UnprocessableException("environmentId and dataObjectId are required");
        }
        String name = requireName(r.name());
        if (!registry.environmentExists(r.environmentId())) {
            throw new NotFoundException("Environment", r.environmentId());
        }
        CatalogViews.ObjectView object = catalog.object(r.dataObjectId())
                .filter(o -> o.environmentId() == r.environmentId())
                .orElseThrow(() -> new NotFoundException("Data object", r.dataObjectId()));
        source(object);
        long storage = storage(r.storageLocationId());
        String subFolder = subFolder(r.subFolder());
        ArchiveViews.RuleSpec rule = resolvedCustomer(r.environmentId(), r.rule());
        rules.resolve(snapshot(object.id(), object.currentVersion()), rule);
        ArchiveViews.ScheduleSpec schedule = schedule(r.schedule());
        try {
            long id = tx.execute(status -> {
                long configId = repository.insertConfig(r.environmentId(), name, object.id(), schedule, clock.instant());
                repository.insertDraft(configId, 1, storage, rule, object.currentVersion(), subFolder, clock.instant());
                return configId;
            });
            return get(id);
        } catch (DuplicateKeyException e) {
            throw new ConflictException("a configuration with this name already exists in the environment");
        }
    }

    /** Replaces the draft and the name; the schedule too when one is given. */
    public ArchiveViews.ConfigView updateDraft(long id, ArchiveViews.ConfigRequest r) {
        if (r == null) {
            throw new UnprocessableException("a request body is required");
        }
        String name = requireName(r.name());
        ArchiveRepository.ConfigRow config = require(id);
        if (r.environmentId() != null && r.environmentId() != config.environmentId()
                || r.dataObjectId() != null && r.dataObjectId() != config.dataObjectId()) {
            throw new UnprocessableException("the environment and data object of a configuration cannot change");
        }
        CatalogViews.ObjectView object = object(config);
        long storage = storage(r.storageLocationId());
        String subFolder = subFolder(r.subFolder());
        ArchiveViews.RuleSpec rule = resolvedCustomer(config.environmentId(), r.rule());
        rules.resolve(snapshot(object.id(), object.currentVersion()), rule);
        ArchiveViews.ScheduleSpec schedule = schedule(r.schedule());
        try {
            tx.executeWithoutResult(status -> {
                ArchiveRepository.ConfigRow locked = lock(id);
                ArchiveRepository.VersionRow draft = draft(id);
                requireSameSubFolder(draft, subFolder);
                repository.updateDraft(draft.id(), storage, rule, object.currentVersion(), clock.instant());
                repository.updateConfig(id, name,
                        schedule == null ? locked.scheduleType() : schedule.type(),
                        schedule == null ? locked.scheduleZone() : schedule.zone(),
                        locked.scheduleEnabled(), locked.onHold(), locked.holdReason(), clock.instant());
            });
        } catch (DuplicateKeyException e) {
            throw new ConflictException("a configuration with this name already exists in the environment");
        }
        return get(id);
    }

    /** A new draft copied from the latest version. */
    public ArchiveViews.ConfigView newVersion(long id) {
        tx.executeWithoutResult(status -> {
            lock(id);
            List<ArchiveRepository.VersionRow> versions = repository.versions(id);
            ArchiveRepository.VersionRow latest = versions.get(versions.size() - 1);
            if (latest.status() == ArchiveViews.Status.DRAFT) {
                throw new ConflictException("the configuration already has a draft");
            }
            repository.insertDraft(id, latest.version() + 1, latest.storageLocationId(), latest.rule(),
                    latest.schemaVersion(), latest.subFolder(), clock.instant());
        });
        return get(id);
    }

    /**
     * Activates the draft and deactivates the version that was active. Refused unless the source is proven
     * read-only, the business (and site, customer) are active in the synced org data, and the live schema of
     * the object equals the catalog's, and the draft is still the one the caller saw.
     */
    public ArchiveViews.ConfigView activate(long id, ArchiveViews.ActivateRequest seen) {
        if (seen == null || seen.version() == null || seen.updatedAt() == null) {
            throw new UnprocessableException("version and updatedAt of the draft being activated are required");
        }
        ArchiveRepository.ConfigRow config = require(id);
        ArchiveRepository.VersionRow draft = draft(id);
        requireSeen(draft, seen);
        CatalogViews.ObjectView object = object(config);
        RegistryRepository.DatabaseRow db = source(object);
        requireReadOnly(db);
        requireOrganisation(config.environmentId(), draft.rule());
        storage(draft.storageLocationId());
        ObjectSchema live = liveSchema(db, object.objectName())
                .orElseThrow(() -> new ConflictException("the object no longer exists in the source database"));
        if (!CanonicalJson.fingerprint(live.definition()).equals(object.fingerprint())) {
            throw new ConflictException("the source schema differs from the catalog: refresh the data object first");
        }
        rules.resolve(snapshot(object.id(), object.currentVersion()), draft.rule());
        tx.executeWithoutResult(status -> {
            lock(id);
            ArchiveRepository.VersionRow current = draft(id);
            requireSeen(current, seen);
            repository.deactivate(id, clock.instant());
            repository.activate(current.id(), object.currentVersion(), clock.instant());
        });
        return get(id);
    }

    private Optional<ObjectSchema> liveSchema(RegistryRepository.DatabaseRow db, String objectName) {
        ResolvedConnection connection = connect(db);
        ReadLimit limit = new ReadLimit(activationTimeoutSeconds);
        try {
            return deadline.call(limit, activationTimeoutSeconds + DEADLINE_GRACE_SECONDS,
                    () -> introspectors.get(db.type()).introspect(connection, objectName, limit));
        } catch (SourceDeadline.Exceeded e) {
            throw new SourceTimeoutException();
        }
    }

    private static void requireSeen(ArchiveRepository.VersionRow draft, ArchiveViews.ActivateRequest seen) {
        if (draft.version() != seen.version() || !draft.updatedAt().equals(seen.updatedAt())) {
            throw new ConflictException("the draft changed since it was read: reload it and activate again");
        }
    }

    public ArchiveViews.ConfigView deactivate(long id) {
        tx.executeWithoutResult(status -> {
            lock(id);
            if (repository.deactivate(id, clock.instant()) == 0) {
                throw new ConflictException("the configuration has no active version");
            }
        });
        return get(id);
    }

    public ArchiveViews.ConfigView schedule(long id, ArchiveViews.ScheduleRequest r) {
        if (r == null || r.enabled() == null) {
            throw new UnprocessableException("enabled is required");
        }
        ArchiveViews.ScheduleSpec spec = r.type() == null && r.zone() == null ? null
                : schedule(new ArchiveViews.ScheduleSpec(r.type(), r.zone()));
        tx.executeWithoutResult(status -> {
            ArchiveRepository.ConfigRow c = lock(id);
            ArchiveViews.ScheduleType type = spec == null ? c.scheduleType() : spec.type();
            String zone = spec == null ? c.scheduleZone() : spec.zone();
            if (r.enabled() && type == null) {
                throw new UnprocessableException("a schedule type and zone are needed to enable the schedule");
            }
            repository.updateConfig(id, c.name(), type, zone, r.enabled(), c.onHold(), c.holdReason(), clock.instant());
        });
        return get(id);
    }

    public ArchiveViews.ConfigView hold(long id, ArchiveViews.HoldRequest r) {
        if (r == null || r.onHold() == null) {
            throw new UnprocessableException("onHold is required");
        }
        String reason = r.onHold() ? holdReason(r.reason()) : null;
        tx.executeWithoutResult(status -> {
            ArchiveRepository.ConfigRow c = lock(id);
            // a repeated hold with no reason keeps the reason it has; a release clears it
            String kept = r.onHold() && reason == null && c.onHold() ? c.holdReason() : reason;
            repository.updateConfig(id, c.name(), c.scheduleType(), c.scheduleZone(), c.scheduleEnabled(),
                    r.onHold(), kept, clock.instant());
        });
        return get(id);
    }

    public ArchiveViews.ConfigView get(long id) {
        return view(require(id));
    }

    public List<ArchiveViews.ConfigView> list(Long environmentId) {
        return repository.configs(environmentId).stream().map(this::view).toList();
    }

    // ---- shared with the preview

    ArchiveRepository.ConfigRow require(long id) {
        return repository.config(id).orElseThrow(() -> new NotFoundException("Archive configuration", id));
    }

    CatalogViews.ObjectView object(ArchiveRepository.ConfigRow config) {
        return catalog.object(config.dataObjectId()).orElseThrow();
    }

    Map<String, Object> snapshot(long objectId, int version) {
        return catalog.snapshot(objectId, version).orElseThrow().definition();
    }

    /** The object's connection, which must still be an active SOURCE. */
    RegistryRepository.DatabaseRow source(CatalogViews.ObjectView object) {
        RegistryRepository.DatabaseRow db = registry.database(object.databaseId()).orElseThrow();
        if (db.role() != DatabaseRole.SOURCE || !db.active()) {
            throw new UnprocessableException("the object's connection is not an active SOURCE");
        }
        return db;
    }

    ResolvedConnection connect(RegistryRepository.DatabaseRow db) {
        try {
            return resolver.resolve(db);
        } catch (Placeholders.MissingVariableException e) {
            throw new UnprocessableException("environment variable " + e.variable() + " is not set");
        }
    }

    // ---- checks

    private void requireReadOnly(RegistryRepository.DatabaseRow db) {
        ConnectionTestResult test = registryService.test(db.id());
        if (test.canWrite() == null) {
            throw new UnprocessableException("cannot prove that the source account is read-only"
                    + (test.reason() == null ? "" : ": " + test.reason()));
        }
        if (test.canWrite()) {
            throw new UnprocessableException("the source account can write; a source must be read-only");
        }
    }

    private void requireOrganisation(long environmentId, ArchiveViews.RuleSpec rule) {
        Scope scope = rule.scope();
        OrgRows.BusinessRow business = org.businesses(environmentId).get(scope.businessId());
        requireActive("business", scope.businessId(), business);
        if (scope.customerId() == null && hasCustomerOwner(rule)) {
            throw customerUnknown(scope.businessId());
        }
        if (scope.siteId() != null) {
            OrgRows.SiteRow site = org.sites(environmentId).get(scope.siteId());
            requireActive("site", scope.siteId(), site);
            if (!Objects.equals(site.businessId(), scope.businessId())) {
                throw new UnprocessableException("site " + scope.siteId() + " does not belong to business "
                        + scope.businessId());
            }
        }
        if (scope.customerId() != null) {
            requireActive("customer", scope.customerId(), org.customers(environmentId).get(scope.customerId()));
            if (!Objects.equals(business.customerId(), scope.customerId())) {
                throw new UnprocessableException("business " + scope.businessId() + " does not belong to customer "
                        + scope.customerId());
            }
        }
    }

    private static void requireActive(String what, long id, OrgRows.Row row) {
        if (row == null) {
            throw new UnprocessableException(what + " " + id + " is not in the synced organisation data (run org sync)");
        }
        if (!row.active()) {
            throw new UnprocessableException(what + " " + id + " is inactive");
        }
    }

    private long storage(Long id) {
        if (id == null || registry.storageLocations().stream().noneMatch(s -> s.id() == id && s.active())) {
            throw new UnprocessableException("storageLocationId must name an active storage location");
        }
        return id;
    }

    private static ArchiveViews.ScheduleSpec schedule(ArchiveViews.ScheduleSpec s) {
        if (s == null) {
            return null;
        }
        if (s.type() == null || s.zone() == null) {
            throw new UnprocessableException("a schedule needs a type and a zone");
        }
        RuleFactory.zone("schedule.zone", s.zone());
        return s;
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank() || name.length() > 200) {
            throw new UnprocessableException("name is required (at most 200 characters)");
        }
        return name.strip();
    }

    private ArchiveRepository.ConfigRow lock(long id) {
        return repository.lockConfig(id).orElseThrow(() -> new NotFoundException("Archive configuration", id));
    }

    /**
     * The rule with its customer, for create, PUT and preview. The customer is filled in from the synced business when
     * the request leaves it out; then the rule is refused unless the business is in the synced organisation data, has a
     * customer, and the customer is that one. Package-private: preview applies the same check to the stored version.
     * This runs before the transaction and the lock. A sync that changes the business after this check is caught at
     * activation, which compares the stored customer with the synced business.
     */
    ArchiveViews.RuleSpec resolvedCustomer(long environmentId, ArchiveViews.RuleSpec rule) {
        ArchiveViews.RuleSpec filled = withCustomer(environmentId, rule);
        Scope scope = filled.scope();
        if (scope == null || scope.businessId() == null) {
            return filled; // rules.resolve refuses a rule without a business
        }
        OrgRows.BusinessRow business = org.businesses(environmentId).get(scope.businessId());
        if (business == null) {
            throw new UnprocessableException("business " + scope.businessId()
                    + " is not in the synced organisation data (run org sync)");
        }
        if (!hasCustomerOwner(filled)) {
            return filled; // the object has no customer owner: eligibility cannot constrain one
        }
        if (scope.customerId() == null) {
            throw customerUnknown(scope.businessId());
        }
        if (!Objects.equals(business.customerId(), scope.customerId())) {
            throw new UnprocessableException("business " + scope.businessId() + " does not belong to customer "
                    + scope.customerId());
        }
        return filled;
    }

    /** Whether the object has a customer field to constrain. Objects without one are not filled in or checked. */
    private static boolean hasCustomerOwner(ArchiveViews.RuleSpec rule) {
        return rule.ownership() != null && rule.ownership().customerField() != null;
    }

    private static UnprocessableException customerUnknown(long businessId) {
        return new UnprocessableException("the customer of business " + businessId
                + " is not known in the synced organisation data (run org sync, then save again)");
    }

    /** The customer of the business, filled in from the synced organisation when the request leaves it out. */
    private ArchiveViews.RuleSpec withCustomer(long environmentId, ArchiveViews.RuleSpec rule) {
        Scope scope = rule.scope();
        if (scope == null || scope.customerId() != null || scope.businessId() == null || !hasCustomerOwner(rule)) {
            return rule;
        }
        OrgRows.BusinessRow business = org.businesses(environmentId).get(scope.businessId());
        if (business == null || business.customerId() == null) {
            return rule;
        }
        return new ArchiveViews.RuleSpec(new Scope(business.customerId(), scope.businessId(), scope.siteId()),
                rule.ownership(), rule.dateField(), rule.retention(), rule.cutoffZone(), rule.windowLowerBound(),
                rule.conditions());
    }

    /**
     * Null when the request leaves it out; otherwise lower-case segments separated by '/', none starting with '.'.
     * The same pattern and 60-character limit as archive_config_version_sub_folder_form in V4_1: change both together.
     */
    private static String subFolder(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (value.length() > 60 || !value.matches("[a-z0-9][a-z0-9._=-]*(/[a-z0-9][a-z0-9._=-]*)*")) {
            throw new UnprocessableException("sub-folder must be lower-case segments separated by '/' "
                    + "(letters, digits, . _ = -), 60 characters at most");
        }
        return value;
    }

    /** A version's sub-folder is fixed when the version is created: a request may repeat it, never change it. */
    private static void requireSameSubFolder(ArchiveRepository.VersionRow draft, String requested) {
        if (requested != null && !requested.equals(draft.subFolder())) {
            throw new UnprocessableException("the sub-folder of a version is set when the version is created "
                    + "and cannot change; create a new version");
        }
    }

    private static String holdReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return null;
        }
        String stripped = reason.strip();
        if (stripped.length() > 200) {
            throw new UnprocessableException("the hold reason is at most 200 characters");
        }
        return stripped;
    }

    private ArchiveRepository.VersionRow draft(long configId) {
        return repository.versions(configId).stream().filter(v -> v.status() == ArchiveViews.Status.DRAFT).findFirst()
                .orElseThrow(() -> new ConflictException("the configuration has no draft; create a new version"));
    }

    private ArchiveViews.ConfigView view(ArchiveRepository.ConfigRow c) {
        CatalogViews.ObjectView object = object(c);
        List<ArchiveViews.VersionView> versions = repository.versions(c.id()).stream().map(v -> {
            int schema = v.status() == ArchiveViews.Status.DRAFT ? object.currentVersion() : v.schemaVersion();
            try {
                ResolvedRule rule = rules.resolve(snapshot(object.id(), schema), v.rule());
                return versionView(v, rules.warnings(rule));
            } catch (UnprocessableException e) {
                // a draft can be outdated by a catalog refresh: show it, with the reason as its warning
                return versionView(v, List.of(e.getMessage()));
            }
        }).toList();
        return new ArchiveViews.ConfigView(c.id(), c.environmentId(), c.name(), c.dataObjectId(),
                new ArchiveViews.ScheduleView(c.scheduleEnabled(), c.scheduleType(), c.scheduleZone()), c.onHold(),
                c.holdReason(), c.createdAt(), c.updatedAt(), versions);
    }

    private static ArchiveViews.VersionView versionView(ArchiveRepository.VersionRow v, List<String> warnings) {
        return new ArchiveViews.VersionView(v.version(), v.status(), v.storageLocationId(), v.rule(), v.schemaVersion(),
                warnings, v.createdAt(), v.updatedAt(), v.activatedAt(), v.subFolder());
    }
}
