package com.lifetrenz.darp.registry;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/** {@code darp.*} settings. {@code baseDir} is the repo root when started by the scripts. */
@ConfigurationProperties(prefix = "darp")
public record DarpProperties(@DefaultValue(".") String baseDir, @DefaultValue Meta meta,
                             @DefaultValue("3000") int connectionTimeoutMs,
                             @DefaultValue Part part, @DefaultValue Zstd zstd) {

    /** Archive part limits (TDD 13: darp.part.max-records, darp.part.max-bytes); bytes are uncompressed line bytes. */
    public record Part(@DefaultValue("250000") long maxRecords, @DefaultValue("512MB") DataSize maxBytes) {
    }

    /** darp.zstd.level (TDD 13). */
    public record Zstd(@DefaultValue("6") int level) {
    }

    /** Metadata database; the password is read from the environment variable named by passwordEnv. */
    public record Meta(@DefaultValue("jdbc:postgresql://127.0.0.1:55432/darp") String url,
                       @DefaultValue("darp") String username,
                       @DefaultValue("LOCAL_META_PG_PASSWORD") String passwordEnv) {
    }
}
