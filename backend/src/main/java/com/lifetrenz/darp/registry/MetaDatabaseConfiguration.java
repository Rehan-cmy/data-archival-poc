package com.lifetrenz.darp.registry;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The application's own metadata database (schemas darp and batch). Password comes from the environment. */
@Configuration
public class MetaDatabaseConfiguration {

    @Bean(destroyMethod = "close")
    DataSource dataSource(DarpProperties props, EnvSource env) {
        DarpProperties.Meta meta = props.meta();
        String metaPw = env.get(meta.passwordEnv()).orElseThrow(() -> new ConnectionsConfigException(
                "Missing environment variable " + meta.passwordEnv() + " (metadata database password). Set it in the environment or in .env."));
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(meta.url());
        cfg.setUsername(meta.username());
        cfg.setPassword(metaPw);
        cfg.setMaximumPoolSize(5);
        cfg.setPoolName("darp-meta");
        cfg.setSchema("darp");
        return new HikariDataSource(cfg);
    }
}
