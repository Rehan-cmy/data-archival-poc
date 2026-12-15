package com.lifetrenz.darp.catalog;

/** A table or collection that exists in a source. estimatedRows is a planner estimate, or null when unknown. */
public record AvailableObject(String schemaName, String name, Long estimatedRows) {
}
