package com.lifetrenz.darp.archivewriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lifetrenz.darp.storage.ArchiveText;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@code checksums.sha256} (plan 4.4: {@code <64 hex>␣␣<relative/posix/path>}, LF only, accepted by sha256sum -c). */
class ChecksumsWriterTest {

    private static final String A = "a".repeat(64);
    private static final String B = "0123456789abcdef".repeat(4);

    @Test
    void eachLineIsHexTwoSpacesAndThePathAndEndsWithALineFeed() {
        byte[] file = ChecksumsWriter.render(List.of(new ChecksumsWriter.Entry(A, "data/t/part-000001.jsonl.zst"),
                new ChecksumsWriter.Entry(B, "manifest.json")));
        assertThat(new String(file, StandardCharsets.UTF_8))
                .isEqualTo(A + "  data/t/part-000001.jsonl.zst\n" + B + "  manifest.json\n");
        assertThat(ArchiveText.violations(file)).isEmpty();
        assertThat(file).doesNotContain((byte) '\r');
    }

    @Test
    void linesAreSortedByPathSoTheFileIsTheSameWhateverTheOrderOfInput() {
        byte[] one = ChecksumsWriter.render(List.of(new ChecksumsWriter.Entry(B, "manifest.json"),
                new ChecksumsWriter.Entry(A, "data/t/part-000001.jsonl.zst")));
        byte[] two = ChecksumsWriter.render(List.of(new ChecksumsWriter.Entry(A, "data/t/part-000001.jsonl.zst"),
                new ChecksumsWriter.Entry(B, "manifest.json")));
        assertThat(one).isEqualTo(two);
    }

    @Test
    void theEntriesCoverEveryPartSidecarAndTheManifestButNotTheChecksumsFileItself() {
        List<ChecksumsWriter.Entry> entries = ChecksumsWriter.entriesFor(
                List.of(ManifestBuilderTest.main(List.of(ManifestBuilderTest.part(1, 3), ManifestBuilderTest.part(2, 3)))),
                B);
        assertThat(entries).extracting(ChecksumsWriter.Entry::path).containsExactlyInAnyOrder(
                "data/activity_audit/part-000001.jsonl.zst", "data/activity_audit/part-000001.ids.jsonl.zst",
                "data/activity_audit/part-000002.jsonl.zst", "data/activity_audit/part-000002.ids.jsonl.zst",
                "manifest.json");
        assertThat(entries).filteredOn(e -> e.path().equals("manifest.json")).extracting(ChecksumsWriter.Entry::sha256)
                .containsExactly(B);
    }

    @Test
    void anEntryThatSha256sumCouldNotReadIsRefused() {
        for (String badPath : new String[] {"", "/abs", "a\\b", "../x", "a/../b", "a b", "a\nb", "a\rb", "a\tb", "./a",
                "a//b", "a/", "*a"}) {
            assertThatThrownBy(() -> ChecksumsWriter.render(List.of(new ChecksumsWriter.Entry(A, badPath))))
                    .as("path '%s'", badPath.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        for (String badHash : new String[] {"A".repeat(64), "a".repeat(63), "a".repeat(65), "g".repeat(64), ""}) {
            assertThatThrownBy(() -> ChecksumsWriter.render(List.of(new ChecksumsWriter.Entry(badHash, "x"))))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void duplicatePathsAndAnEmptyListAreRefused() {
        assertThatThrownBy(() -> ChecksumsWriter.render(List.of(new ChecksumsWriter.Entry(A, "x"),
                new ChecksumsWriter.Entry(B, "x")))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChecksumsWriter.render(List.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
