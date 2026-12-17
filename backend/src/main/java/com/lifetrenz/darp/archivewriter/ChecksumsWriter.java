package com.lifetrenz.darp.archivewriter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code checksums.sha256} (plan 4.4, TDD 7.6): one line per file, {@code <64 hex>}, two spaces, the relative POSIX
 * path, a line feed (never a carriage return), so {@code sha256sum -c checksums.sha256} run in the execution folder
 * accepts it. Lists every part, every sidecar and the manifest; not itself and not {@code _FINALIZED}. Lines are sorted by
 * path so the same files always give the same bytes.
 */
public final class ChecksumsWriter {

    private static final Pattern HEX = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern PATH = Pattern.compile("[A-Za-z0-9._=-]+(/[A-Za-z0-9._=-]+)*");

    /** A file and the SHA-256 of its stored bytes. */
    public record Entry(String sha256, String path) {
    }

    private ChecksumsWriter() {
    }

    public static byte[] render(List<Entry> entries) {
        if (entries == null || entries.isEmpty()) {
            throw new IllegalArgumentException("checksums.sha256 needs at least one file");
        }
        Set<String> paths = new HashSet<>();
        List<Entry> sorted = new ArrayList<>(entries);
        for (Entry entry : sorted) {
            Missing.check(entry, "checksum entry");
            if (entry.sha256() == null || !HEX.matcher(entry.sha256()).matches()) {
                throw new IllegalArgumentException("A checksum must be 64 lower-case hex digits");
            }
            if (entry.path() == null || !PATH.matcher(entry.path()).matches() || hasDotSegment(entry.path())) {
                throw new IllegalArgumentException("Not a plain relative path that sha256sum can read");
            }
            if (!paths.add(entry.path())) {
                throw new IllegalArgumentException("A path is listed twice");
            }
        }
        sorted.sort(Comparator.comparing(Entry::path));
        StringBuilder text = new StringBuilder();
        for (Entry entry : sorted) {
            text.append(entry.sha256()).append("  ").append(entry.path()).append('\n');
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static boolean hasDotSegment(String path) {
        for (String segment : path.split("/")) {
            if (segment.equals(".") || segment.equals("..")) {
                return true;
            }
        }
        return false;
    }

    /** One entry per part file and sidecar of the objects, plus the manifest itself. */
    public static List<Entry> entriesFor(List<ManifestData.ObjectEntry> objects, String manifestSha256) {
        Missing.check(objects, "objects");
        Missing.check(manifestSha256, "manifestSha256");
        List<Entry> entries = new ArrayList<>();
        for (ManifestData.ObjectEntry object : objects) {
            Missing.check(object, "object");
            Missing.check(object.parts(), "parts");
            for (PartInfo part : object.parts()) {
                Missing.check(part, "part");
                entries.add(new Entry(part.dataSha256(), part.dataRelativeKey()));
                entries.add(new Entry(part.sidecarSha256(), part.sidecarRelativeKey()));
            }
        }
        entries.add(new Entry(manifestSha256, ArchiveLayout.MANIFEST));
        return entries;
    }
}
