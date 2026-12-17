package com.lifetrenz.darp.storage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Where archive files live (plan T08, 4.4; TDD 8.1). A key is a '/'-separated path of lower-case segments, for example
 * {@code env=local/cust=1/exec=000123/part-0001.jsonl}; the exact tokens {@code _FINALIZED} and {@code site=ALL} are
 * the only upper-case segments. Storage never changes the bytes it is given: text rules (UTF-8, no BOM, LF only)
 * belong to the writers and are checked with {@link ArchiveText}.
 *
 * <p>Publishing is two steps so the caller can record its intent in between (TDD 6.2 "two-phase publish"):
 * {@link #openTempWrite} and write, close the {@link TempObject}, record {@code PUBLISHING} with its
 * {@link TempObject#tempKey()}, {@link TempObject#size()} and {@link TempObject#sha256()}, then {@link #publish(TempObject)}.
 * There is no rename, no append and no delete of a published object. A published key is never overwritten.</p>
 */
public interface ArchiveStorage {

    /**
     * Starts writing the object for {@code key}. Nothing is visible under the key until {@link #publish(TempObject)}.
     *
     * @throws ArchiveKeyExistsException if the key is already published (fails before any byte is written)
     * @throws InvalidArchiveKeyException if the key breaks the key rules
     */
    TempObject openTempWrite(String key) throws IOException;

    /**
     * Reopens a closed temp left by an earlier run (crash between writing and publishing), so the caller can compare
     * its size and SHA-256 with what it recorded and then publish it.
     *
     * @throws ArchiveKeyNotFoundException if the temp does not exist
     * @throws InvalidArchiveKeyException if the temp key is not a temp of this storage or is not next to {@code key}
     */
    TempObject reopenTemp(String tempKey, String key) throws IOException;

    /**
     * Publishes a closed temp under its key, all or nothing. On failure the temp is kept (the caller decides, for
     * example evidence for a failed part); remove it with {@link #deleteTemp(String)}.
     *
     * @throws ArchiveKeyExistsException if the key is already published; the first file is kept
     * @throws IllegalStateException if the temp is not closed
     */
    ObjectInfo publish(TempObject temp) throws IOException;

    /** One-step publish for small files: write, close and publish; the temp is removed if anything fails. */
    default ObjectInfo publish(String key, InputStream content) throws IOException {
        TempObject temp = openTempWrite(key);
        try {
            content.transferTo(temp);
            temp.close();
            return publish(temp);
        } catch (IOException | RuntimeException e) {
            try {
                temp.close();
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            try {
                deleteTemp(temp.tempKey());
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    default ObjectInfo publish(String key, byte[] content) throws IOException {
        return publish(key, new ByteArrayInputStream(content));
    }

    /** Opens a published file; the caller closes the stream. */
    InputStream open(String key) throws IOException;

    default byte[] readAll(String key) throws IOException {
        try (InputStream in = open(key)) {
            return in.readAllBytes();
        }
    }

    /** Size and SHA-256 of a published file, or empty if it does not exist. The local backend reads the file to get the hash. */
    Optional<ObjectInfo> head(String key) throws IOException;

    boolean exists(String key) throws IOException;

    /** Keys of every published file under the prefix (a directory key, or empty for all), sorted, temp files excluded. */
    List<String> list(String prefix) throws IOException;

    /** Deletes one temp object. Returns false if it did not exist. Published objects cannot be deleted. */
    boolean deleteTemp(String tempKey) throws IOException;

    /**
     * Removes leftover temp files under the prefix. Returns how many were removed. Call it at start-up or recovery only,
     * after every part recorded as PUBLISHING has been settled, and never while a publish may be running.
     */
    int deleteTemps(String prefix) throws IOException;

    /**
     * Usable bytes left where the archive is stored, or empty if the backend cannot tell. T08 only reports it; the
     * threshold check before each part belongs to T10 (TDD 8.2).
     */
    OptionalLong freeSpace() throws IOException;
}
