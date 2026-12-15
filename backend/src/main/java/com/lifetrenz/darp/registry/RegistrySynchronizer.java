package com.lifetrenz.darp.registry;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Start-up upsert (runs before the web server accepts requests) of connections.yml into the registry tables; entries removed from YAML go inactive. */
@Component
public class RegistrySynchronizer implements SmartInitializingSingleton {

    private static final Logger LOG = LoggerFactory.getLogger(RegistrySynchronizer.class);

    private final ConnectionsConfig config;
    private final RegistryRepository repository;
    private final TransactionTemplate tx;
    private final Path baseDir;

    public RegistrySynchronizer(ConnectionsConfig config, RegistryRepository repository,
                                TransactionTemplate tx, DarpProperties props) {
        this.config = config;
        this.repository = repository;
        this.tx = tx;
        this.baseDir = Path.of(props.baseDir());
    }

    @Override
    public void afterSingletonsInstantiated() {
        // Fail before touching the database when a storage root is unusable.
        config.storage().forEach(s -> StorageRoots.prepare(baseDir, s.name(), s.root()));
        tx.executeWithoutResult(status -> sync());
        LOG.info("Registry synchronised: {} environment(s), {} storage location(s)",
                config.environments().size(), config.storage().size());
    }

    void sync() {
        Set<String> codes = new HashSet<>();
        for (ConnectionsConfig.EnvironmentEntry env : config.environments()) {
            long envId = repository.upsertEnvironment(env.code(), env.name());
            codes.add(env.code());
            Set<String> names = new HashSet<>();
            for (ConnectionsConfig.DatabaseEntry db : env.databases()) {
                repository.upsertDatabase(envId, db.name(), db.role(), db.type(), options(db));
                names.add(db.name());
            }
            repository.deactivateDatabasesExcept(envId, names);
        }
        repository.deactivateEnvironmentsExcept(codes);
        repository.deactivateDatabasesOfInactiveEnvironments();
        Set<String> storageNames = new HashSet<>();
        for (ConnectionsConfig.StorageEntry s : config.storage()) {
            repository.upsertStorage(s.name(), s.root());
            storageNames.add(s.name());
        }
        repository.deactivateStorageExcept(storageNames);
    }

    /** What is persisted: connection coordinates as written, never a password key. */
    static Map<String, Object> options(ConnectionsConfig.DatabaseEntry db) {
        Map<String, Object> options = new LinkedHashMap<>();
        if (db.type() == DatabaseType.POSTGRESQL) {
            options.put("url", db.url());
            options.put("username", db.username());
        } else {
            options.put("uri", db.uri());
            options.put("database", db.database());
        }
        return options;
    }
}
