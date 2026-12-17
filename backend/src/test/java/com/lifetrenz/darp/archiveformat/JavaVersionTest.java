package com.lifetrenz.darp.archiveformat;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Double and float text ({@link CanonicalFormat#doubleText}, {@link CanonicalFormat#floatText}) is the shortest text
 * that reads back to the same value only on Java 19 or later (JDK-4511638). Older runtimes print longer or different
 * text for some values, which would change record hashes. The build must therefore require Java 19 or later.
 */
class JavaVersionTest {

    private static final int FIRST_SHORTEST_ROUND_TRIP_JAVA = 19;

    @Test
    void thePomRequiresJava19OrLater() throws IOException {
        String pom = Files.readString(Path.of("pom.xml"), StandardCharsets.UTF_8);

        Matcher version = Pattern.compile("<java\\.version>\\s*(\\d+)\\s*</java\\.version>").matcher(pom);

        assertThat(version.find()).as("pom.xml sets java.version").isTrue();
        assertThat(Integer.parseInt(version.group(1))).isGreaterThanOrEqualTo(FIRST_SHORTEST_ROUND_TRIP_JAVA);
        assertThat(pom).as("the Spring Boot parent turns java.version into the compiler release")
                .contains("<artifactId>spring-boot-starter-parent</artifactId>");
    }

    @Test
    void theRuntimeThatRunsTheTestsIsJava19OrLater() {
        assertThat(Runtime.version().feature()).isGreaterThanOrEqualTo(FIRST_SHORTEST_ROUND_TRIP_JAVA);
    }
}
