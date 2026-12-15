package com.lifetrenz.darp.registry;

import java.nio.file.Path;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Loads connections.yml and the environment source; a bad file stops start-up here. */
@Configuration
@EnableConfigurationProperties(DarpProperties.class)
public class ConnectionsConfiguration {

    @Bean
    EnvSource envSource(DarpProperties props) {
        Path dotEnv = Path.of(props.baseDir()).resolve(".env");
        return new LayeredEnvSource(System::getenv, DotEnvReader.read(dotEnv));
    }

    @Bean
    ConnectionsConfig connectionsConfig(DarpProperties props, EnvSource env) {
        return ConnectionsLoader.load(Path.of(props.baseDir()).resolve("config/connections.yml"), env);
    }
}
