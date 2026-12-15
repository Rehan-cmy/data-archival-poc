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
        Path dir = Path.of("src", "main", "java", "com", "lifetrenz", "darp", "storage");
        List<String> hits = new ArrayList<>();
        int scanned = 0;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                scanned++;
                String code = Files.readString(file).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
                for (String call : FORBIDDEN) {
                    if (code.contains(call)) {
                        hits.add(file.getFileName() + " uses " + call);
                    }
                }
            }
        }
        assertThat(scanned).as("source files scanned (the working directory must be backend\\)").isGreaterThanOrEqualTo(5);
        assertThat(hits).isEmpty();
    }
}
