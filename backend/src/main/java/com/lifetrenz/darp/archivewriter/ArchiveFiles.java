package com.lifetrenz.darp.archivewriter;

import com.lifetrenz.darp.storage.ArchiveStorage;
import com.lifetrenz.darp.storage.ObjectInfo;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Writes {@code manifest.json} and then {@code checksums.sha256} for an execution. Neither is ever overwritten.
 *
 * <p>Crash-safe in two steps, like {@link PartSettler}: {@link #prepare} builds both files in memory and returns their
 * {@link Record} (size and SHA-256), which the caller saves before anything is published; {@link #settle} publishes only
 * what is missing and checks what exists against the record. A manifest that is already published is never rebuilt (its
 * {@code createdAt} stays); a missing one is rebuilt only if the result is byte for byte the recorded one. It can run any
 * number of times. The {@code _FINALIZED} marker is not written here: it follows a passed verification (T11).</p>
 */
public final class ArchiveFiles {

    /** Size and SHA-256 of the two files, saved by the caller before publishing. */
    public record Record(long manifestBytes, String manifestSha256, long checksumsBytes, String checksumsSha256) {
        public Record {
            Missing.check(manifestSha256, "manifestSha256");
            Missing.check(checksumsSha256, "checksumsSha256");
        }
    }

    /** The bytes of both files and their record. */
    public record Prepared(byte[] manifest, byte[] checksums, Record record) {
    }

    private ArchiveFiles() {
    }

    /**
     * Builds both files and records them. Refuses a manifest whose {@code executionId} is not the exec folder of the layout
     * or whose parts are not in that folder.
     */
    public static Prepared prepare(ArchiveLayout layout, ManifestData data) {
        Missing.check(layout, "layout");
        byte[] manifest = ManifestBuilder.build(data);
        if (!layout.executionFolderId().equals(data.executionId())) {
            throw new IllegalArgumentException("The execution id of the manifest is not the execution folder of the archive ("
                    + "exec=" + layout.executionFolderId() + ")");
        }
        for (ManifestData.ObjectEntry object : data.objects()) {
            for (PartInfo part : object.parts()) {
                requireInExecution(layout, part.dataKey(), part.dataRelativeKey());
                requireInExecution(layout, part.sidecarKey(), part.sidecarRelativeKey());
            }
        }
        String manifestSha = sha256(manifest);
        byte[] checksums = checksumsFor(data, manifestSha);
        return new Prepared(manifest, checksums, new Record(manifest.length, manifestSha, checksums.length, sha256(checksums)));
    }

    private static void requireInExecution(ArchiveLayout layout, String key, String relative) {
        if (!key.startsWith(layout.prefix() + "/") || !layout.relative(key).equals(relative)) {
            throw new IllegalArgumentException("A part of the manifest is not in the execution folder of the archive");
        }
    }

    /** One call for a clean run: {@link #prepare} then {@link #settle}. */
    public static ManifestFiles publishManifestAndChecksums(ArchiveStorage storage, ArchiveLayout layout, ManifestData data)
            throws IOException {
        return settle(storage, layout, data, prepare(layout, data).record());
    }

    /**
     * Publishes the manifest and then the checksums file, whichever is missing, after checking everything that exists
     * against {@code record}. Nothing is published unless every check passed.
     *
     * @throws ManifestSettlementException if a published file is not the recorded one, the checksums cannot be the recorded
     *         ones, or a missing manifest cannot be rebuilt identically
     */
    public static ManifestFiles settle(ArchiveStorage storage, ArchiveLayout layout, ManifestData data, Record record)
            throws IOException {
        Missing.check(storage, "storage");
        Missing.check(record, "record");
        Prepared rebuilt = prepare(layout, data);
        String manifestKey = layout.manifestKey();
        String checksumsKey = layout.checksumsKey();
        byte[] checksums = checksumsFor(data, record.manifestSha256());
        if (checksums.length != record.checksumsBytes() || !sha256(checksums).equals(record.checksumsSha256())) {
            throw new ManifestSettlementException("The checksums.sha256 for these parts and the recorded manifest.json is not "
                    + "the recorded checksums.sha256 (size or SHA-256 differs)");
        }
        Optional<ObjectInfo> manifest = storage.head(manifestKey);
        if (manifest.isPresent()) {
            requireRecorded("manifest.json", manifest.get(), record.manifestBytes(), record.manifestSha256());
        } else if (rebuilt.manifest().length != record.manifestBytes()
                || !rebuilt.record().manifestSha256().equals(record.manifestSha256())) {
            throw new ManifestSettlementException("manifest.json is not published and cannot be rebuilt as the recorded file "
                    + "(size or SHA-256 differs); it is not rebuilt with other values");
        }
        Optional<ObjectInfo> existingChecksums = storage.head(checksumsKey);
        if (existingChecksums.isPresent()) {
            requireRecorded("checksums.sha256", existingChecksums.get(), record.checksumsBytes(), record.checksumsSha256());
        }

        ObjectInfo manifestInfo = manifest.isPresent() ? manifest.get()
                : publish(storage, manifestKey, "manifest.json", rebuilt.manifest());
        ObjectInfo checksumsInfo = existingChecksums.isPresent() ? existingChecksums.get()
                : publish(storage, checksumsKey, "checksums.sha256", checksums);
        return new ManifestFiles(manifestInfo, checksumsInfo);
    }

    private static ObjectInfo publish(ArchiveStorage storage, String key, String what, byte[] content) throws IOException {
        ObjectInfo info = storage.publish(key, content);
        if (info.size() != content.length || !info.sha256().equals(sha256(content))) {
            throw new ManifestSettlementException(what + " was published but is not the file that was written");
        }
        Optional<ObjectInfo> onDisk = storage.head(key);
        if (onDisk.isEmpty() || onDisk.get().size() != content.length) {
            throw new ManifestSettlementException(what + " was published but its size on disk is not " + content.length
                    + " bytes");
        }
        return info;
    }

    private static void requireRecorded(String what, ObjectInfo info, long bytes, String sha256)
            throws ManifestSettlementException {
        if (info.size() != bytes || !info.sha256().equals(sha256)) {
            throw new ManifestSettlementException(what + " is published but is not the recorded file (size or SHA-256 "
                    + "differs); it is kept as evidence");
        }
    }

    private static byte[] checksumsFor(ManifestData data, String manifestSha256) {
        return ChecksumsWriter.render(ChecksumsWriter.entriesFor(data.objects(), manifestSha256));
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
