package com.lifetrenz.darp.catalog;

import java.util.List;
import java.util.Map;

/**
 * What introspection found. {@code definition} is the fingerprinted part (stable under refresh);
 * {@code stats} is informational and never fingerprinted. {@code primaryKey} is the key columns in key
 * order (PostgreSQL) or ["_id"] (MongoDB).
 */
public record ObjectSchema(String schemaName, String name, List<String> primaryKey,
                           Map<String, Object> definition, Map<String, Object> stats) {
}
