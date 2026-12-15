package com.lifetrenz.darp.org;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Mechanical check for the documented data-ownership exception (plan 2.2, T04): product code may read the
 * core (org) tables in exactly one class, CoreDbOrgSource.
 */
class CoreAccessIsolationTest {

    private static final java.util.regex.Pattern CORE_TABLES = java.util.regex.Pattern.compile(
            "system_master|\\b(from|join)\\s+customer(_business(_site)?)?\\b|customer_business(_site)?\\b",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    @Test
    void onlyCoreDbOrgSourceMentionsTheCoreTables() throws IOException {
        Path main = Path.of("src", "main", "java");
        try (Stream<Path> files = Files.walk(main)) {
            List<String> offenders = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().equals("CoreDbOrgSource.java"))
                    .filter(p -> {
                        try {
                            String text = Files.readString(p);
                            return CORE_TABLES.matcher(text).find();
                        } catch (IOException e) {
                            throw new IllegalStateException(e);
                        }
                    })
                    .map(p -> p.getFileName().toString()).toList();
            assertThat(offenders).as("classes other than CoreDbOrgSource that mention core tables").isEmpty();
        }
        assertThat(Files.readString(main.resolve("com/lifetrenz/darp/org/CoreDbOrgSource.java")))
                .contains("system_master").contains("DOCUMENTED POC EXCEPTION");
    }
}
