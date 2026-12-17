package com.lifetrenz.darp.archivewriter;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdInputStream;
import com.lifetrenz.darp.storage.ArchiveText;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Java stand-in for {@code zstd -t} and {@code sha256sum -c} (plan 4.3 "tests use the Java ArchiveCheck class"), written
 * independently of the writers: it uses only the zstd library's reader and the JDK. Tests also run the real tools
 * (see {@link ExternalTools}); this class is what proves the same things where the tools are absent. Test code only.
 */
final class ArchiveCheck {

    private static final byte[] ZSTD_MAGIC = {(byte) 0x28, (byte) 0xB5, (byte) 0x2F, (byte) 0xFD};

    private ArchiveCheck() {
    }

    /** What {@code zstd -t} would verify, plus the T09 rules: exactly one frame, content checksum present, decodes fully. */
    static byte[] decompressSingleFrameWithChecksum(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        if (bytes.length < 6) {
            throw new AssertionError(file.getFileName() + ": too short for a zstd frame");
        }
        for (int i = 0; i < 4; i++) {
            if (bytes[i] != ZSTD_MAGIC[i]) {
                throw new AssertionError(file.getFileName() + ": not a zstd frame (magic)");
            }
        }
        boolean checksumFlag = (bytes[4] & 0x04) != 0;
        if (!checksumFlag) {
            throw new AssertionError(file.getFileName() + ": the frame has no content checksum");
        }
        long frameSize = Zstd.findFrameCompressedSize(bytes);
        if (frameSize != bytes.length) {
            throw new AssertionError(file.getFileName() + ": the file is not exactly one frame (frame " + frameSize
                    + " bytes, file " + bytes.length + " bytes)");
        }
        try (ZstdInputStream in = new ZstdInputStream(new ByteArrayInputStream(bytes))) {
            return in.readAllBytes();
        }
    }

    /** The lines of a decompressed text file (UTF-8, LF-terminated), after the text rules are checked. */
    static List<String> textLines(byte[] content, String name) {
        List<String> violations = ArchiveText.violations(content);
        if (!violations.isEmpty()) {
            throw new AssertionError(name + " breaks the text rules: " + violations);
        }
        String text = new String(content, StandardCharsets.UTF_8);
        List<String> lines = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines.add(text.substring(start, i));
                start = i + 1;
            }
        }
        return lines;
    }

    /** {@code sha256sum -c checksums.sha256} run in Java in {@code dir}; one "path: OK" line per entry, or an AssertionError. */
    static List<String> checksums(Path dir) throws IOException {
        byte[] file = Files.readAllBytes(dir.resolve("checksums.sha256"));
        List<String> violations = ArchiveText.violations(file);
        if (!violations.isEmpty()) {
            throw new AssertionError("checksums.sha256 breaks the text rules: " + violations);
        }
        List<String> report = new ArrayList<>();
        for (String line : textLines(file, "checksums.sha256")) {
            if (line.length() < 67 || line.charAt(64) != ' ' || line.charAt(65) != ' ') {
                throw new AssertionError("Not a '<64 hex>  <path>' line: " + line);
            }
            String expected = line.substring(0, 64);
            String path = line.substring(66);
            if (!expected.matches("[0-9a-f]{64}") || path.startsWith("/") || path.contains("\\") || path.contains("..")) {
                throw new AssertionError("Bad checksum line: " + line);
            }
            String actual = sha256(Files.readAllBytes(dir.resolve(path)));
            if (!actual.equals(expected)) {
                throw new AssertionError(path + ": FAILED");
            }
            report.add(path + ": OK");
        }
        if (report.isEmpty()) {
            throw new AssertionError("checksums.sha256 lists no file");
        }
        return report;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Every {@code *.zst} under {@code dir} must pass the single-frame check; returns one report line each. */
    static List<String> zstdFiles(Path dir) throws IOException {
        List<String> report = new ArrayList<>();
        try (var stream = Files.walk(dir)) {
            for (Path file : stream.filter(f -> f.toString().endsWith(".zst")).sorted().toList()) {
                byte[] plain = decompressSingleFrameWithChecksum(file);
                report.add(dir.relativize(file).toString().replace('\\', '/') + ": single frame, content checksum, "
                        + Files.size(file) + " -> " + plain.length + " bytes");
            }
        }
        if (report.isEmpty()) {
            throw new AssertionError("no .zst file under " + dir);
        }
        return report;
    }

    /** Data part and sidecar match one to one: same count, same order, n = line number, h = SHA-256 of the stored line. */
    static void sidecarMatchesData(Path dataFile, Path sidecarFile) throws IOException {
        List<String> data = textLines(decompressSingleFrameWithChecksum(dataFile), dataFile.getFileName().toString());
        List<String> sidecar = textLines(decompressSingleFrameWithChecksum(sidecarFile),
                sidecarFile.getFileName().toString());
        if (data.size() != sidecar.size()) {
            throw new AssertionError("data has " + data.size() + " lines, sidecar has " + sidecar.size());
        }
        for (int i = 0; i < data.size(); i++) {
            String h = sha256(data.get(i).getBytes(StandardCharsets.UTF_8));
            String expectedTail = ",\"h\":\"" + h + "\",\"n\":" + (i + 1) + "}";
            String line = sidecar.get(i);
            if (!line.startsWith("{\"id\":") || !line.endsWith(expectedTail)) {
                throw new AssertionError("sidecar line " + (i + 1) + " does not match data line " + (i + 1));
            }
        }
    }
}
