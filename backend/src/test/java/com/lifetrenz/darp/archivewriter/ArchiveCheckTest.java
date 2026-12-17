package com.lifetrenz.darp.archivewriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.luben.zstd.ZstdOutputStream;
import com.lifetrenz.darp.archiveformat.RecordIdentity;
import com.lifetrenz.darp.storage.LocalArchiveStorage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The Java checker is itself checked: each rule it claims to enforce must fail on a file that breaks it. */
class ArchiveCheckTest {

    @TempDir
    Path dir;

    private static byte[] frame(String text, boolean checksum) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZstdOutputStream zs = new ZstdOutputStream(out, 6)) {
            zs.setChecksum(checksum);
            zs.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    private Path write(String name, byte[] bytes) throws IOException {
        Path file = dir.resolve(name);
        Files.write(file, bytes);
        return file;
    }

    @Test
    void aGoodFramePasses() throws IOException {
        assertThat(ArchiveCheck.decompressSingleFrameWithChecksum(write("a.zst", frame("{\"id\":1}\n", true))))
                .isEqualTo("{\"id\":1}\n".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aFrameWithoutAContentChecksumIsRefused() throws IOException {
        Path file = write("a.zst", frame("{\"id\":1}\n", false));
        assertThatThrownBy(() -> ArchiveCheck.decompressSingleFrameWithChecksum(file)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("checksum");
    }

    @Test
    void twoFramesInOneFileAreRefused() throws IOException {
        byte[] one = frame("a\n", true);
        byte[] two = new byte[one.length * 2];
        System.arraycopy(one, 0, two, 0, one.length);
        System.arraycopy(one, 0, two, one.length, one.length);
        Path file = write("a.zst", two);
        assertThatThrownBy(() -> ArchiveCheck.decompressSingleFrameWithChecksum(file)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("one frame");
    }

    @Test
    void trailingBytesATruncationAGarbageFileAndAFlippedByteAreRefused() throws IOException {
        byte[] good = frame("some text that is long enough to have a body\n".repeat(20), true);
        byte[] trailing = java.util.Arrays.copyOf(good, good.length + 1);
        byte[] truncated = java.util.Arrays.copyOf(good, good.length - 3);
        byte[] flipped = good.clone();
        flipped[flipped.length / 2] ^= 0x10;
        for (byte[] bad : new byte[][] {trailing, truncated, flipped, "not zstd at all".getBytes(StandardCharsets.UTF_8)}) {
            Path file = write("bad.zst", bad);
            assertThatThrownBy(() -> ArchiveCheck.decompressSingleFrameWithChecksum(file)).isInstanceOf(Throwable.class);
        }
    }

    @Test
    void textWithACarriageReturnOrABomOrNoFinalLineFeedIsRefused() {
        for (String bad : new String[] {"a\r\nb\n", "﻿a\n", "a\nb"}) {
            assertThatThrownBy(() -> ArchiveCheck.textLines(bad.getBytes(StandardCharsets.UTF_8), "x"))
                    .isInstanceOf(AssertionError.class);
        }
    }

    @Test
    void checksumsDetectsAWrongHashAMissingFileAndABadLine() throws IOException {
        Files.writeString(dir.resolve("f.txt"), "hello");
        String good = ArchiveCheck.sha256("hello".getBytes(StandardCharsets.UTF_8));
        Files.writeString(dir.resolve("checksums.sha256"), good + "  f.txt\n");
        assertThat(ArchiveCheck.checksums(dir)).containsExactly("f.txt: OK");
        Files.writeString(dir.resolve("checksums.sha256"), "0".repeat(64) + "  f.txt\n");
        assertThatThrownBy(() -> ArchiveCheck.checksums(dir)).hasMessageContaining("f.txt");
        Files.writeString(dir.resolve("checksums.sha256"), good + "  missing.txt\n");
        assertThatThrownBy(() -> ArchiveCheck.checksums(dir)).isInstanceOf(Throwable.class);
        Files.writeString(dir.resolve("checksums.sha256"), good + " f.txt\n");
        assertThatThrownBy(() -> ArchiveCheck.checksums(dir)).isInstanceOf(AssertionError.class);
        Files.writeString(dir.resolve("checksums.sha256"), good + "  f.txt\r\n");
        assertThatThrownBy(() -> ArchiveCheck.checksums(dir)).isInstanceOf(AssertionError.class);
    }

    @Test
    void theSidecarCheckDetectsAWrongCountOrderHashOrLineNumber() throws Exception {
        LocalArchiveStorage storage = new LocalArchiveStorage(dir.resolve("a"));
        ArchiveLayout layout = ArchiveLayout.of("local", 1, 1, null, 1, 1);
        PartSetWriter set = PartSetWriters.open(storage, layout, "t", PartWriterTest.BIG);
        for (int i = 1; i <= 3; i++) {
            set.append(PartWriterTest.line(i), RecordIdentity.ofPg((long) i));
        }
        PartInfo part = set.finish().get(0);
        Path data = dir.resolve("a").resolve(part.dataKey());
        Path sidecar = dir.resolve("a").resolve(part.sidecarKey());
        ArchiveCheck.sidecarMatchesData(data, sidecar);

        String dataText = new String(ArchiveCheck.decompressSingleFrameWithChecksum(data), StandardCharsets.UTF_8);
        String sideText = new String(ArchiveCheck.decompressSingleFrameWithChecksum(sidecar), StandardCharsets.UTF_8);
        String[] sideLines = sideText.split("\n");

        Path d2 = write("d2.zst", frame(dataText.replace("record-2", "record-X"), true));
        assertThatThrownBy(() -> ArchiveCheck.sidecarMatchesData(d2, sidecar)).isInstanceOf(AssertionError.class);
        Path s3 = write("s3.zst", frame(sideLines[0] + "\n" + sideLines[1] + "\n", true));
        assertThatThrownBy(() -> ArchiveCheck.sidecarMatchesData(data, s3)).isInstanceOf(AssertionError.class);
        Path s4 = write("s4.zst", frame(sideLines[1] + "\n" + sideLines[0] + "\n" + sideLines[2] + "\n", true));
        assertThatThrownBy(() -> ArchiveCheck.sidecarMatchesData(data, s4)).isInstanceOf(AssertionError.class);
        Path s5 = write("s5.zst", frame(sideText.replace("\"n\":2", "\"n\":7"), true));
        assertThatThrownBy(() -> ArchiveCheck.sidecarMatchesData(data, s5)).isInstanceOf(AssertionError.class);
    }
}
