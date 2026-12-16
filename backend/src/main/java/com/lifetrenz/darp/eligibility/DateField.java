package com.lifetrenz.darp.eligibility;

import java.time.ZoneId;

/**
 * The field the retention is measured on. {@code storedZone} is the zone a zone-less TIMESTAMP is stored in
 * (required for TIMESTAMP, must be null otherwise).
 */
public record DateField(String name, DateFieldType type, ZoneId storedZone) {
}
