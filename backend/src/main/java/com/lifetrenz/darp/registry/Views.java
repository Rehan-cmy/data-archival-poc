package com.lifetrenz.darp.registry;

import java.util.Map;

/** Read models returned by the registry API (no secrets by construction). */
public final class Views {

    private Views() {
    }

    public record EnvironmentView(long id, String code, String name, boolean active) {
    }

    public record DatabaseView(long id, long environmentId, String name, DatabaseRole role, DatabaseType type,
                               boolean active, Map<String, Object> options) {
    }

    public record StorageView(long id, String name, String root, String absolutePath, boolean active) {
    }
}
