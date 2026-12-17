package com.lifetrenz.darp.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** Mechanical check of plan 4.4 for the storage package: forbidden calls must not appear in its code (comments ignored; a textual scan, so a "//" or "/*" inside a string literal can hide a token). */
class StorageSourceRulesTest {

    private static final List<String> FORBIDDEN = List.of("ATOMIC_MOVE", "REPLACE_EXISTING", "lineSeparator",
            "println", "%n", "\\r\\n", "Files.writeString", "FileWriter", "PrintWriter");

    @Test
    void noForbiddenCallInTheStorageMainSources() throws IOException {
        scan("storage", FORBIDDEN, 5);
    }

    /** The codecs write the lines of archive files (plan 4.4 LF only): no platform line separator, no CRLF, no println. */
    @Test
    void noPlatformLineEndingCallInTheCodecMainSources() throws IOException {
        scan("archiveformat", List.of("lineSeparator", "println", "%n", "\\r\\n", "Files.writeString", "FileWriter",
                "PrintWriter"), 8);
    }

    /** The writers write the lines of archive files (plan 4.4 LF only): same rules as the codecs. */
    @Test
    void noPlatformLineEndingCallInTheWriterMainSources() throws IOException {
        scan("archivewriter", List.of("lineSeparator", "println", "%n", "\\r\\n", "Files.writeString", "FileWriter",
                "PrintWriter", "ATOMIC_MOVE", "REPLACE_EXISTING"), 8);
    }

    private static void scan(String packageName, List<String> forbidden, int atLeast) throws IOException {
        Path dir = Path.of("src", "main", "java", "com", "lifetrenz", "darp", packageName);
        List<String> hits = new ArrayList<>();
        int scanned = 0;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                scanned++;
                String code = Files.readString(file).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
                for (String call : forbidden) {
                    if (code.contains(call)) {
                        hits.add(file.getFileName() + " uses " + call);
                    }
                }
            }
        }
        assertThat(scanned).as("source files scanned (the working directory must be backend\\)").isGreaterThanOrEqualTo(atLeast);
        assertThat(hits).isEmpty();
    }
}
