package com.lifetrenz.darp.catalog;

import com.lifetrenz.darp.org.ConflictException;
import com.lifetrenz.darp.org.UnprocessableException;
import com.lifetrenz.darp.registry.ConnectionResolver;
import com.lifetrenz.darp.registry.DatabaseRole;
import com.lifetrenz.darp.registry.DatabaseType;
import com.lifetrenz.darp.registry.NotFoundException;
import com.lifetrenz.darp.registry.Placeholders;
import com.lifetrenz.darp.registry.RegistryRepository;
import com.lifetrenz.darp.registry.ResolvedConnection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Catalog use cases. Source introspection runs outside any metadata transaction; the snapshot, version and
 * relation writes then happen in one. Introspection only ever uses the one SOURCE connection of the object.
 */
@Service
public class CatalogService {

    public record RegisterResult(CatalogViews.ObjectView object, boolean created) {
    }

    private final RegistryRepository registry;
    private final CatalogRepository repository;
    private final ConnectionResolver resolver;
    private final TransactionTemplate tx;
    private final Map<DatabaseType, SchemaIntrospector> introspectors = new EnumMap<>(DatabaseType.class);

    public CatalogService(RegistryRepository registry, CatalogRepository repository, ConnectionResolver resolver,
                          TransactionTemplate tx, List<SchemaIntrospector> introspectors) {
        this.registry = registry;
        this.repository = repository;
        this.resolver = resolver;
        this.tx = tx;
        introspectors.forEach(i -> this.introspectors.put(i.type(), i));
    }

    public List<CatalogViews.AvailableView> available(long environmentId, long databaseId) {
        RegistryRepository.DatabaseRow db = source(environmentId, databaseId);
        Map<CatalogRepository.ObjectKey, Long> registered = repository.registeredNames(databaseId);
        return introspectors.get(db.type()).available(connect(db)).stream()
                .map(a -> {
                    Long id = registered.get(new CatalogRepository.ObjectKey(a.schemaName(), a.name()));
                    return new CatalogViews.AvailableView(a.schemaName(), a.name(), a.estimatedRows(), id != null, id);
                })
                .toList();
    }

    public RegisterResult register(long environmentId, CatalogViews.RegisterRequest request) {
        if (request == null || request.databaseId() == null || request.objectName() == null
                || request.objectName().isBlank()) {
            throw new UnprocessableException("databaseId and objectName are required");
        }
        RegistryRepository.DatabaseRow db = source(environmentId, request.databaseId());
        String schemaName = introspectors.get(db.type()).schemaName();
        Optional<CatalogViews.ObjectView> existing = repository.objectByName(db.id(), schemaName, request.objectName());
        if (existing.isPresent()) {
            return new RegisterResult(existing.get(), false);
        }
        ObjectSchema schema = introspectors.get(db.type()).introspect(connect(db), request.objectName())
                .orElseThrow(() -> new NotFoundException("Object is not present in the source database"));
        String key = keyOf(db.type(), schema);
        try {
            long id = tx.execute(status -> {
                repository.lockDatabase(db.id());
                long objectId = repository.insertObject(db.id(), schema.schemaName(), schema.name(), kind(db.type()), key);
                repository.insertSnapshot(objectId, 1, CanonicalJson.fingerprint(schema.definition()),
                        schema.definition(), schema.stats());
                repository.rebuildRelations(db.id());
                return objectId;
            });
            return new RegisterResult(repository.object(id).orElseThrow(), true);
        } catch (DuplicateKeyException e) {
            // a concurrent registration of the same object won: idempotent, return it
            return new RegisterResult(
                    repository.objectByName(db.id(), schema.schemaName(), request.objectName()).orElseThrow(), false);
        }
    }

    public CatalogViews.RefreshView refresh(long objectId) {
        CatalogViews.ObjectView object = repository.object(objectId)
                .orElseThrow(() -> new NotFoundException("Data object", objectId));
        RegistryRepository.DatabaseRow db = registry.database(object.databaseId()).orElseThrow();
        if (!db.active()) {
            throw new UnprocessableException("the source connection is no longer configured");
        }
        ObjectSchema schema = introspectors.get(db.type()).introspect(connect(db), object.objectName())
                .orElseThrow(() -> new ConflictException("The object no longer exists in the source database"));
        String key = keyOf(db.type(), schema);
        String fingerprint = CanonicalJson.fingerprint(schema.definition());
        return tx.execute(status -> {
            repository.lockObject(objectId);
            CatalogViews.ObjectView current = repository.object(objectId).orElseThrow();
            if (current.fingerprint().equals(fingerprint)) {
                repository.updateStats(objectId, current.currentVersion(), schema.stats());
                return new CatalogViews.RefreshView(current, false, current.currentVersion());
            }
            int next = current.currentVersion() + 1;
            repository.insertSnapshot(objectId, next, fingerprint, schema.definition(), schema.stats());
            repository.setVersion(objectId, next, key);
            repository.lockDatabase(db.id());
            repository.rebuildRelations(db.id());
            return new CatalogViews.RefreshView(repository.object(objectId).orElseThrow(), true, current.currentVersion());
        });
    }

    public List<CatalogViews.ObjectView> list(long environmentId, Long databaseId) {
        if (!registry.environmentExists(environmentId)) {
            throw new NotFoundException("Environment", environmentId);
        }
        return repository.objectsOfEnvironment(environmentId, databaseId);
    }

    public CatalogViews.ObjectDetailView detail(long objectId) {
        CatalogViews.ObjectView o = repository.object(objectId).orElseThrow(() -> new NotFoundException("Data object", objectId));
        return new CatalogViews.ObjectDetailView(o, repository.relationsOf(objectId));
    }

    public CatalogViews.SchemaView schema(long objectId, Integer version) {
        repository.object(objectId).orElseThrow(() -> new NotFoundException("Data object", objectId));
        CatalogViews.SchemaView stored = repository.snapshot(objectId, version)
                .orElseThrow(() -> new NotFoundException("Schema version " + version + " of data object " + objectId + " not found"));
        return new CatalogViews.SchemaView(stored.objectId(), stored.version(), stored.fingerprint(), stored.capturedAt(),
                SchemaRedaction.redact(stored.definition()), SchemaRedaction.redactStats(stored.stats()));
    }

    private RegistryRepository.DatabaseRow source(long environmentId, long databaseId) {
        if (!registry.environmentExists(environmentId)) {
            throw new NotFoundException("Environment", environmentId);
        }
        RegistryRepository.DatabaseRow db = registry.database(databaseId)
                .filter(d -> d.environmentId() == environmentId)
                .orElseThrow(() -> new NotFoundException("Database", databaseId));
        if (db.role() != DatabaseRole.SOURCE || !db.active()) {
            throw new UnprocessableException("only an active SOURCE connection can be introspected");
        }
        return db;
    }

    private ResolvedConnection connect(RegistryRepository.DatabaseRow db) {
        try {
            return resolver.resolve(db);
        } catch (Placeholders.MissingVariableException e) {
            throw new UnprocessableException("environment variable " + e.variable() + " is not set");
        }
    }

    /** PostgreSQL needs exactly one primary-key column; MongoDB always uses _id. */
    private static String keyOf(DatabaseType type, ObjectSchema schema) {
        if (type == DatabaseType.MONGODB) {
            return "_id";
        }
        return switch (schema.primaryKey().size()) {
            case 0 -> throw new UnprocessableException("table has no primary key; it cannot be registered");
            case 1 -> schema.primaryKey().get(0);
            default -> throw new UnprocessableException("composite primary key ("
                    + schema.primaryKey().size() + " columns) is not supported");
        };
    }

    private static String kind(DatabaseType type) {
        return type == DatabaseType.MONGODB ? "MONGODB_COLLECTION" : "POSTGRESQL_TABLE";
    }
}
