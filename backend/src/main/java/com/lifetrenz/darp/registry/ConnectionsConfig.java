package com.lifetrenz.darp.registry;

import java.util.List;
import java.util.Optional;

/** Parsed and validated {@code connections.yml}. Strings still hold {@code ${VAR}} templates. */
public record ConnectionsConfig(List<StorageEntry> storage, List<EnvironmentEntry> environments) {

    public record StorageEntry(String name, String root) {
    }

    public record EnvironmentEntry(String code, String name, List<DatabaseEntry> databases) {
    }

    /** One connection as written in YAML; {@code password} is a template and is never stored. */
    public record DatabaseEntry(String name, DatabaseRole role, DatabaseType type,
                                String url, String username, String password, String uri, String database) {

        @Override
        public String toString() {
            return "DatabaseEntry[" + name + ", " + role + ", " + type + "]";
        }
    }

    public Optional<DatabaseEntry> find(String environmentCode, String databaseName) {
        return environments.stream()
                .filter(e -> e.code().equals(environmentCode))
                .flatMap(e -> e.databases().stream())
                .filter(d -> d.name().equals(databaseName))
                .findFirst();
    }
}
