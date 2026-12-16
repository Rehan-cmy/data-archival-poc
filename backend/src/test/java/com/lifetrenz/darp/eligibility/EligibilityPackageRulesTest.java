package com.lifetrenz.darp.eligibility;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Plan 2.2 rules for this package, as a check: pure library, explicit clock and zone, no values in SQL text. */
class EligibilityPackageRulesTest {

    static final Path DIR = Path.of("src", "main", "java", "com", "lifetrenz", "darp", "eligibility");

    private static List<Path> sources() throws IOException {
        try (Stream<Path> s = Files.list(DIR)) {
            return s.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }

    private static String code(Path p) throws IOException {
        // comments removed; string literals kept (SQL fragments live in them)
        return Files.readString(p).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)//.*$", "");
    }

    @Test
    void thePackageIsAPureLibrary() throws IOException {
        List<Path> files = sources();
        assertThat(files.size()).isGreaterThanOrEqualTo(20);
        for (Path p : files) {
            String c = code(p);
            assertThat(c).as(p.getFileName() + " imports").doesNotContain("org.springframework").doesNotContain("java.sql")
                    .doesNotContain("javax.sql").doesNotContain("com.mongodb.client");
        }
    }

    @Test
    void noMachineClockOrZoneIsEverRead() throws IOException {
        Pattern machine = Pattern.compile("systemDefault\\(\\)|Clock\\.system|Instant\\.now\\(\\)|LocalDate\\.now\\(\\)"
                + "|LocalDateTime\\.now\\(\\)|ZonedDateTime\\.now\\(\\)|System\\.currentTimeMillis|new Date\\(\\)|TimeZone\\.getDefault");
        for (Path p : sources()) {
            assertThat(machine.matcher(code(p)).find()).as(p.getFileName() + " reads the machine clock or zone").isFalse();
        }
    }

    @Test
    void sqlIsBuiltOnlyFromSnapshotIdentifiersAndPlaceholders() throws IOException {
        String c = code(DIR.resolve("PgPredicateTranslator.java"));
        assertThat(c).doesNotContain("String.format").doesNotContain(".formatted(").doesNotContain("StringBuilder");
        // a value is only ever added through the params list: no concatenation of a param/value into the clause text
        assertThat(c).doesNotContain("String.valueOf").doesNotContain("c.values().get(0) +").doesNotContain("+ c.values()");
        // every identifier comes from SnapshotIdentifiers
        assertThat(Pattern.compile("ids\\.(table|column)\\(").matcher(c).results().count()).isGreaterThanOrEqualTo(3);
    }
}
