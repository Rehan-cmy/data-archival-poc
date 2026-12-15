package com.lifetrenz.darp.registry;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class RegistryService {

    private static final Pattern USER_INFO = Pattern.compile("(?<=//)[^/@]*@");

    private final RegistryRepository repository;
    private final ConnectionsConfig config;
    private final EnvSource env;
    private final Path baseDir;
    private final Map<DatabaseType, ConnectionTester> testers = new java.util.EnumMap<>(DatabaseType.class);

    public RegistryService(RegistryRepository repository, ConnectionsConfig config, EnvSource env,
                           DarpProperties props, List<ConnectionTester> testers) {
        this.repository = repository;
        this.config = config;
        this.env = env;
        this.baseDir = Path.of(props.baseDir());
        testers.forEach(t -> this.testers.put(t.type(), t));
    }

    public List<Views.EnvironmentView> environments() {
        return repository.environments();
    }

    public List<Views.DatabaseView> databases(long environmentId) {
        if (!repository.environmentExists(environmentId)) {
            throw new NotFoundException("Environment", environmentId);
        }
        return repository.databasesOf(environmentId).stream().map(RegistryService::view).toList();
    }

    public List<Views.StorageView> storageLocations() {
        return repository.storageLocations().stream()
                .map(s -> new Views.StorageView(s.id(), s.name(), s.root(),
                        StorageRoots.resolve(baseDir, s.root()).toString(), s.active()))
                .toList();
    }

    public ConnectionTestResult test(long databaseId) {
        RegistryRepository.DatabaseRow row = repository.database(databaseId)
                .orElseThrow(() -> new NotFoundException("Database", databaseId));
        var entry = config.find(row.environmentCode(), row.name());
        if (!row.active() || entry.isEmpty()) {
            return ConnectionTestResult.unreachable("connection is no longer in connections.yml");
        }
        ResolvedConnection resolved;
        try {
            resolved = resolve(row.id(), entry.get());
        } catch (Placeholders.MissingVariableException e) {
            return ConnectionTestResult.unreachable("environment variable " + e.variable() + " is not set");
        }
        return testers.get(row.type()).test(resolved);
    }

    private ResolvedConnection resolve(long id, ConnectionsConfig.DatabaseEntry d) {
        return new ResolvedConnection(id, d.name(), d.role(), d.type(),
                Placeholders.resolve(d.url(), env), Placeholders.resolve(d.username(), env),
                Placeholders.resolve(d.password(), env), Placeholders.resolve(d.uri(), env),
                Placeholders.resolve(d.database(), env));
    }

    static Views.DatabaseView view(RegistryRepository.DatabaseRow row) {
        Map<String, Object> options = new LinkedHashMap<>(row.options());
        options.computeIfPresent("uri", (k, v) -> USER_INFO.matcher(String.valueOf(v)).replaceFirst("***@"));
        options.remove("password");
        return new Views.DatabaseView(row.id(), row.environmentId(), row.name(), row.role(), row.type(),
                row.active(), options);
    }
}
