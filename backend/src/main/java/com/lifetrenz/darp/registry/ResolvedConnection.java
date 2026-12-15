package com.lifetrenz.darp.registry;

/** A connection with its secrets resolved. Lives only in memory; toString never shows secrets. */
public record ResolvedConnection(long id, String name, DatabaseRole role, DatabaseType type,
                                 String url, String username, String password, String uri, String database) {

    @Override
    public String toString() {
        return "ResolvedConnection[" + id + ", " + name + ", " + role + ", " + type + "]";
    }
}
