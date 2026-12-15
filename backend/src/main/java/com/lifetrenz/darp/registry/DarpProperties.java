package com.lifetrenz.darp.registry;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code darp.*} settings. {@code baseDir} is the repo root when started by the scripts. */
@ConfigurationProperties(prefix = "darp")
public record DarpProperties(@DefaultValue(".") String baseDir, @DefaultValue Meta meta,
                             @DefaultValue("3000") int connectionTimeoutMs) {

    /** Metadata database; the password is read from the environment variable named by passwordEnv. */
    public record Meta(@DefaultValue("jdbc:postgresql://127.0.0.1:55432/darp") String url,
                       @DefaultValue("darp") String username,
                       @DefaultValue("LOCAL_META_PG_PASSWORD") String passwordEnv) {
    }
}
