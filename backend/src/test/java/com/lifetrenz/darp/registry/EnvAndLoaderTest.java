package com.lifetrenz.darp.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EnvAndLoaderTest {

    @TempDir
    Path dir;

    private Path write(String name, String content) throws Exception {
        Path p = dir.resolve(name);
        Files.writeString(p, content);
        return p;
    }

    @Test
    void dotEnvParsesCommentsQuotesAndExport() throws Exception {
        Path f = write(".env", "# c\nA=1\nexport B=\"two words\"\nC='x'\n\nBAD LINE\nEMPTY=\n");
        assertThat(DotEnvReader.read(f)).containsEntry("A", "1").containsEntry("B", "two words")
                .containsEntry("C", "x").containsEntry("EMPTY", "");
        assertThat(DotEnvReader.read(dir.resolve("absent"))).isEmpty();
    }

    @Test
    void processEnvironmentWinsOverDotEnvAndBlankCountsAsUnset() {
        EnvSource env = new LayeredEnvSource(
                n -> Map.of("FROM_PROC", "p", "BLANK_PROC", " ").get(n),
                Map.of("FROM_PROC", "file", "ONLY_FILE", "f", "BLANK_PROC", "fallback", "EMPTY", ""));
        assertThat(env.get("FROM_PROC")).contains("p");
        assertThat(env.get("ONLY_FILE")).contains("f");
        assertThat(env.get("BLANK_PROC")).contains("fallback");
        assertThat(env.get("EMPTY")).isEmpty();
        assertThat(env.get("NOPE")).isEmpty();
    }

    @Test
    void placeholdersResolveAndNameTheMissingVariable() {
        EnvSource env = new LayeredEnvSource(n -> null, Map.of("U", "alice", "P", "p$1"));
        assertThat(Placeholders.resolve("mongodb://${U}:${P}@h", env)).isEqualTo("mongodb://alice:p$1@h");
        assertThatThrownBy(() -> Placeholders.resolve("${U}${NOPE}", env))
                .isInstanceOfSatisfying(Placeholders.MissingVariableException.class, e -> assertThat(e.variable()).isEqualTo("NOPE"));
    }

    @Test
    void loaderReadsAValidFile() throws Exception {
        Path f = write("c.yml", """
                storage:
                  - { name: local-default, root: ./data/archive }
                environments:
                  - code: local
                    name: Local fixtures
                    databases:
                      - { name: core, role: CORE_ORG, type: POSTGRESQL, url: "jdbc:postgresql://127.0.0.1:55433/core", username: darp_reader, password: "${PW}" }
                      - { name: clin, role: SOURCE, type: MONGODB, uri: "mongodb://u:${PW}@127.0.0.1:57017/?replicaSet=rs0", database: D }
                """);
        ConnectionsConfig cfg = ConnectionsLoader.load(f, new LayeredEnvSource(n -> null, Map.of("PW", "x")));
        assertThat(cfg.storage()).hasSize(1);
        assertThat(cfg.environments().get(0).databases()).extracting(ConnectionsConfig.DatabaseEntry::name)
                .containsExactly("core", "clin");
        assertThat(cfg.find("local", "clin")).isPresent();
        assertThat(cfg.find("local", "core").orElseThrow().toString()).doesNotContain("PW").doesNotContain("password");
    }

    @Test
    void loaderRejectsUnknownRoleTypeAndUnknownKeys() throws Exception {
        EnvSource env = new LayeredEnvSource(n -> null, Map.of("PW", "x"));
        String head = "environments:\n  - code: l\n    databases:\n";
        Path badRole = write("r.yml", head + "      - { name: a, role: WRITER, type: POSTGRESQL, url: u, username: x, password: \"${PW}\" }\n");
        assertThatThrownBy(() -> ConnectionsLoader.load(badRole, env))
                .hasMessageContaining("unknown role 'WRITER'").hasMessageContaining("database 'a'");
        Path badType = write("t.yml", head + "      - { name: a, role: SOURCE, type: ORACLE, url: u }\n");
        assertThatThrownBy(() -> ConnectionsLoader.load(badType, env)).hasMessageContaining("unknown type 'ORACLE'");
        Path typo = write("k.yml", head + "      - { name: a, role: SOURCE, type: POSTGRESQL, pasword: z }\n");
        assertThatThrownBy(() -> ConnectionsLoader.load(typo, env)).isInstanceOf(ConnectionsConfigException.class);
    }

    @Test
    void loaderRejectsPostgresWithoutPassword() throws Exception {
        Path f = write("p.yml", "environments:\n  - code: l\n    databases:\n      - { name: a, role: SOURCE, type: POSTGRESQL, url: u, username: x }\n");
        assertThatThrownBy(() -> ConnectionsLoader.load(f, k -> java.util.Optional.empty())).hasMessageContaining("missing 'password'");
    }

    @Test
    void loaderRejectsALiteralPasswordInsideAUrlOrUri() throws Exception {
        EnvSource env = new LayeredEnvSource(n -> null, Map.of("PW", "x"));
        String probe = "pw" + java.util.UUID.randomUUID().toString().replace("-", "");
        String head = "environments:\n  - code: l\n    databases:\n";
        Path uri = write("u.yml", head + "      - { name: m, role: SOURCE, type: MONGODB, uri: \"mongodb://u:" + probe + "@h/?a=b\", database: D }\n");
        assertThatThrownBy(() -> ConnectionsLoader.load(uri, env)).hasMessageContaining("must be a ${VAR} placeholder")
                .hasMessageNotContaining(probe);
        Path jdbc = write("j.yml", head + "      - { name: p, role: SOURCE, type: POSTGRESQL, url: \"jdbc:postgresql://h/d?user=u&password=" + probe + "\", username: u, password: \"${PW}\" }\n");
        assertThatThrownBy(() -> ConnectionsLoader.load(jdbc, env)).hasMessageContaining("must be a ${VAR} placeholder");
        Path ok = write("ok.yml", head + "      - { name: m, role: SOURCE, type: MONGODB, uri: \"mongodb://u:${PW}@h/?a=b\", database: D }\n");
        assertThat(ConnectionsLoader.load(ok, env).environments()).hasSize(1);
    }
}
