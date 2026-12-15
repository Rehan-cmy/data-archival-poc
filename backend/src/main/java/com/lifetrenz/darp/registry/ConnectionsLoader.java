package com.lifetrenz.darp.registry;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Reads and validates {@code connections.yml}; any problem is fatal and clearly worded. */
public final class ConnectionsLoader {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);

    private ConnectionsLoader() {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    record RawFile(List<RawStorage> storage, List<RawEnvironment> environments) {
    }

    record RawStorage(String name, String root) {
    }

    record RawEnvironment(String code, String name, List<RawDatabase> databases) {
    }

    record RawDatabase(String name, String role, String type, String url, String username,
                       String password, String uri, String database) {
    }

    public static ConnectionsConfig load(Path file, EnvSource env) {
        RawFile raw;
        try {
            raw = YAML.readValue(Files.readString(file), RawFile.class);
        } catch (IOException e) {
            throw new ConnectionsConfigException("Cannot read " + file.getFileName() + ": "
                    + e.getClass().getSimpleName() + " (check the file exists and is valid YAML)");
        }
        if (raw == null) {
            throw new ConnectionsConfigException(file.getFileName() + " is empty");
        }
        List<ConnectionsConfig.StorageEntry> storage = new ArrayList<>();
        Set<String> storageNames = new HashSet<>();
        for (RawStorage s : nullSafe(raw.storage())) {
            require(s.name(), "storage entry needs a name");
            require(s.root(), "storage '" + s.name() + "' needs a root");
            if (!storageNames.add(s.name())) {
                throw new ConnectionsConfigException("Duplicate storage name '" + s.name() + "'");
            }
            storage.add(new ConnectionsConfig.StorageEntry(s.name(), s.root()));
        }
        List<ConnectionsConfig.EnvironmentEntry> environments = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        for (RawEnvironment e : nullSafe(raw.environments())) {
            require(e.code(), "environment needs a code");
            if (!codes.add(e.code())) {
                throw new ConnectionsConfigException("Duplicate environment code '" + e.code() + "'");
            }
            List<ConnectionsConfig.DatabaseEntry> databases = new ArrayList<>();
            Set<String> names = new HashSet<>();
            for (RawDatabase d : nullSafe(e.databases())) {
                require(d.name(), "environment '" + e.code() + "': database needs a name");
                if (!names.add(d.name())) {
                    throw new ConnectionsConfigException(where(e.code(), d.name()) + ": duplicate database name");
                }
                databases.add(toEntry(e.code(), d, env));
            }
            environments.add(new ConnectionsConfig.EnvironmentEntry(e.code(), e.name() == null ? e.code() : e.name(), databases));
        }
        return new ConnectionsConfig(storage, environments);
    }

    private static ConnectionsConfig.DatabaseEntry toEntry(String envCode, RawDatabase d, EnvSource env) {
        String where = where(envCode, d.name());
        DatabaseRole role = parse(DatabaseRole.class, d.role(), where, "role");
        DatabaseType type = parse(DatabaseType.class, d.type(), where, "type");
        if (type == DatabaseType.POSTGRESQL) {
            requireField(d.url(), where, "url");
            requireField(d.username(), where, "username");
            requireField(d.password(), where, "password");
        } else {
            requireField(d.uri(), where, "uri");
            requireField(d.database(), where, "database");
        }
        rejectLiteralSecrets(d.url(), d.uri(), where);
        checkPlaceholders(d.url(), where, "url", env);
        checkPlaceholders(d.username(), where, "username", env);
        checkPlaceholders(d.password(), where, "password", env);
        checkPlaceholders(d.uri(), where, "uri", env);
        checkPlaceholders(d.database(), where, "database", env);
        return new ConnectionsConfig.DatabaseEntry(d.name(), role, type, d.url(), d.username(), d.password(), d.uri(), d.database());
    }

    private static final java.util.regex.Pattern URI_CREDENTIAL = java.util.regex.Pattern.compile("//[^/@:]*:([^/@]*)@");
    private static final java.util.regex.Pattern QUERY_CREDENTIAL = java.util.regex.Pattern.compile("[?&;]password=([^&;]*)", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** A password inside a url/uri must be a pure ${VAR}; a literal would be persisted and returned by the API. */
    private static void rejectLiteralSecrets(String url, String uri, String where) {
        for (String value : new String[] {url, uri}) {
            if (value == null) {
                continue;
            }
            for (java.util.regex.Pattern p : new java.util.regex.Pattern[] {URI_CREDENTIAL, QUERY_CREDENTIAL}) {
                java.util.regex.Matcher m = p.matcher(value);
                while (m.find()) {
                    if (!m.group(1).matches("\\$\\{[A-Za-z_][A-Za-z0-9_]*}")) {
                        throw new ConnectionsConfigException(where
                                + ": a password inside url/uri must be a ${VAR} placeholder, not a literal");
                    }
                }
            }
        }
    }

    private static void checkPlaceholders(String template, String where, String field, EnvSource env) {
        for (String name : Placeholders.names(template)) {
            if (env.get(name).isEmpty()) {
                throw new ConnectionsConfigException("Missing environment variable " + name
                        + " (referenced by " + where + ", field '" + field + "'). Set it in the environment or in .env.");
            }
        }
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value, String where, String field) {
        requireField(value, where, field);
        try {
            return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ConnectionsConfigException(where + ": unknown " + field + " '" + value + "'");
        }
    }

    private static String where(String envCode, String dbName) {
        return "environment '" + envCode + "', database '" + dbName + "'";
    }

    private static void requireField(String value, String where, String field) {
        if (value == null || value.isBlank()) {
            throw new ConnectionsConfigException(where + ": missing '" + field + "'");
        }
    }

    private static void require(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new ConnectionsConfigException(message);
        }
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list == null ? List.of() : list;
    }
}
