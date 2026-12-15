package com.lifetrenz.darp.registry;

import org.springframework.stereotype.Component;

/** Turns a registry row into a connection with resolved secrets (in memory only). */
@Component
public class ConnectionResolver {

    private final ConnectionsConfig config;
    private final EnvSource env;

    public ConnectionResolver(ConnectionsConfig config, EnvSource env) {
        this.config = config;
        this.env = env;
    }

    /** @throws Placeholders.MissingVariableException when a referenced variable is unset (names the variable only) */
    public ResolvedConnection resolve(RegistryRepository.DatabaseRow row) {
        ConnectionsConfig.DatabaseEntry d = config.find(row.environmentCode(), row.name())
                .orElseThrow(() -> new IllegalStateException("connection is no longer in connections.yml"));
        return new ResolvedConnection(row.id(), d.name(), d.role(), d.type(),
                Placeholders.resolve(d.url(), env), Placeholders.resolve(d.username(), env),
                Placeholders.resolve(d.password(), env), Placeholders.resolve(d.uri(), env),
                Placeholders.resolve(d.database(), env));
    }
}
