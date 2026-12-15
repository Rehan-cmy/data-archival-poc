package com.lifetrenz.darp.registry;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ConnectionsStartupTest {

    private static final String YAML = """
            storage:
              - name: local-default
                root: ./data/archive
            environments:
              - code: local
                name: Local fixtures
                databases:
                  - { name: core, role: CORE_ORG, type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:55433/core", username: darp_reader, password: "${DARP_TEST_MISSING_VAR}" }
            """;

    @TempDir
    Path baseDir;

    @Test
    void missingEnvironmentVariableFailsStartupWithAClearMessage() throws Exception {
        Files.createDirectories(baseDir.resolve("config"));
        Files.writeString(baseDir.resolve("config/connections.yml"), YAML);

        new ApplicationContextRunner()
                .withUserConfiguration(ConnectionsConfiguration.class)
                .withPropertyValues("darp.base-dir=" + baseDir.toString().replace('\\', '/'))
                .run(context -> {
                    assertThat(context).hasFailed();
                    Throwable root = context.getStartupFailure();
                    StringBuilder chain = new StringBuilder();
                    for (Throwable t = root; t != null; t = t.getCause()) {
                        chain.append(t.getMessage()).append('\n');
                    }
                    assertThat(chain.toString())
                            .contains("DARP_TEST_MISSING_VAR")
                            .contains("environment 'local'")
                            .contains("database 'core'");
                });
    }

    @Test
    void missingMetadataPasswordVariableFailsStartupNamingIt() throws Exception {
        Files.createDirectories(baseDir.resolve("config"));
        Files.writeString(baseDir.resolve("config/connections.yml"), "environments: []\n");

        new ApplicationContextRunner()
                .withUserConfiguration(ConnectionsConfiguration.class, MetaDatabaseConfiguration.class)
                .withPropertyValues("darp.base-dir=" + baseDir.toString().replace('\\', '/'),
                        "darp.meta.password-env=DARP_TEST_NO_SUCH_META_VAR")
                .run(context -> {
                    assertThat(context).hasFailed();
                    StringBuilder chain = new StringBuilder();
                    for (Throwable t = context.getStartupFailure(); t != null; t = t.getCause()) {
                        chain.append(t.getMessage()).append('\n');
                    }
                    assertThat(chain.toString()).contains("DARP_TEST_NO_SUCH_META_VAR");
                });
    }
}
