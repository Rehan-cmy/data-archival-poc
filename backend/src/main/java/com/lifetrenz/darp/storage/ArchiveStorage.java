package com.lifetrenz.darp.storage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * Where archive files live (plan T08, 4.4). A key is a '/'-separated path of lower-case segments, for example
 * {@code env=local/cust=1/exec=000123/part-0001.jsonl}. Storage never changes the bytes it is given: text rules (UTF-8,
 * no BOM, LF only) belong to the writers and are checked with {@link ArchiveText}.
 */
public interface ArchiveStorage {

    /**
     * Publishes the content under the key, all or nothing. A reader never sees a half-written file.
     *
     * @throws ArchiveKeyExistsException if the key is already published; the first file is kept
     * @throws InvalidArchiveKeyException if the key breaks the key rules
     */
    void publish(String key, InputStream content) throws IOException;

    default void publish(String key, byte[] content) throws IOException {
        publish(key, new ByteArrayInputStream(content));
    }

    /** Opens a published file; the caller closes the stream. */
    InputStream open(String key) throws IOException;

    default byte[] readAll(String key) throws IOException {
        try (InputStream in = open(key)) {
            return in.readAllBytes();
        }
    }

    boolean exists(String key) throws IOException;

    /** Keys of every published file under the prefix (a directory key, or empty for all), sorted, temp files excluded. */
    List<String> list(String prefix) throws IOException;

    /** Deletes a published file. Returns false if it did not exist. */
    boolean delete(String key) throws IOException;

    /**
     * Removes leftover temp files under the prefix (a crash between write and publish). Returns how many were removed.
     * Call it at start-up or recovery only, never while a publish may be running: it would delete that publish's temp.
     */
    int deleteTemps(String prefix) throws IOException;
}
