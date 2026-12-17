package com.lifetrenz.darp.archivewriter;

import com.lifetrenz.darp.registry.DarpProperties;

/**
 * When a part rolls and how it is compressed (TDD 13). {@code maxBytes} counts uncompressed line bytes including the
 * line feed. Passed to the writers by constructor; there is no Spring wiring in T09.
 */
public record PartLimits(long maxRecords, long maxBytes, int zstdLevel) {

    public static final long DEFAULT_MAX_RECORDS = 250_000;
    public static final long DEFAULT_MAX_BYTES = 512L * 1024 * 1024;
    public static final int DEFAULT_ZSTD_LEVEL = 6;

    public PartLimits {
        if (maxRecords < 1) {
            throw new IllegalArgumentException("darp.part.max-records must be at least 1");
        }
        if (maxBytes < 1) {
            throw new IllegalArgumentException("darp.part.max-bytes must be at least 1");
        }
        if (zstdLevel < 1 || zstdLevel > 22) {
            throw new IllegalArgumentException("darp.zstd.level must be between 1 and 22");
        }
    }

    public static PartLimits defaults() {
        return new PartLimits(DEFAULT_MAX_RECORDS, DEFAULT_MAX_BYTES, DEFAULT_ZSTD_LEVEL);
    }

    public static PartLimits from(DarpProperties properties) {
        return new PartLimits(properties.part().maxRecords(), properties.part().maxBytes().toBytes(),
                properties.zstd().level());
    }
}
