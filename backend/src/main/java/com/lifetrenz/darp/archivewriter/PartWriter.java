package com.lifetrenz.darp.archivewriter;

import com.github.luben.zstd.ZstdOutputStream;
import com.lifetrenz.darp.archiveformat.RecordHasher;
import com.lifetrenz.darp.archiveformat.RecordIdentity;
import com.lifetrenz.darp.archiveformat.CanonicalFormat;
import com.lifetrenz.darp.storage.ArchiveStorage;
import com.lifetrenz.darp.storage.ObjectInfo;
import com.lifetrenz.darp.storage.TempObject;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Writes one part: a JSON Lines data file and its identity sidecar, each one zstd frame with a content checksum
 * (TDD 7.2, 7.5). Lines are streamed through the compressor into temp objects; nothing but a small buffer is held in
 * memory. The data file and the sidecar always get the same records in the same order: record n of one is line n of
 * the other.
 *
 * <p>Life cycle: {@link #append} records, {@link #finish()} closes both temps (the caller can now record PUBLISHING from
 * the returned {@link ClosedPart}), {@link #publish()} makes both files visible under their final keys. If a record is
 * refused or any write or publish fails, the part is failed for good: it can never be finished or published, and
 * {@link #close()} removes its temp files if it was never finished. A finished part keeps its temps so it can be settled.
 * A published object cannot be removed, so if the sidecar fails to publish after the data file was published, the data
 * file stays and the sidecar temp is kept: call {@link PartSettler#settle} with the {@link ClosedPart} that was recorded
 * as PUBLISHING (the writer itself cannot publish again).</p>
 *
 * <p>A part is never empty: an object with no records writes no part. Not thread-safe.</p>
 */
public final class PartWriter implements AutoCloseable {

    private final ArchiveStorage storage;
    private final ArchiveLayout layout;
    private final String objectFolder;
    private final int partNo;
    private final PartLimits limits;
    private final String dataKey;
    private final String sidecarKey;

    private TempObject dataTemp;
    private TempObject sidecarTemp;
    private OutputStream dataOut;
    private OutputStream sidecarOut;
    private long records;
    private long uncompressedBytes;
    private RecordIdentity firstId;
    private RecordIdentity lastId;
    private boolean failed;
    private ClosedPart closed;
    private boolean published;
    private boolean released;

    public PartWriter(ArchiveStorage storage, ArchiveLayout layout, String objectFolder, int partNo, PartLimits limits) {
        this.storage = Objects.requireNonNull(storage);
        this.layout = Objects.requireNonNull(layout);
        this.objectFolder = objectFolder;
        this.partNo = partNo;
        this.limits = Objects.requireNonNull(limits);
        this.dataKey = layout.dataPartKey(objectFolder, partNo);
        this.sidecarKey = layout.sidecarKey(objectFolder, partNo);
    }

    /** True if this record fits: an empty part takes any record, otherwise both limits must still hold afterwards. */
    public boolean accepts(String canonicalLine) {
        return fits(encode(canonicalLine).length);
    }

    private boolean fits(int lineBytes) {
        return records == 0
                || (records + 1 <= limits.maxRecords() && uncompressedBytes + lineBytes + 1 <= limits.maxBytes());
    }

    /**
     * Adds one record: its canonical line and its identity.
     *
     * @throws IllegalStateException if the record does not fit (the caller rolls to the next part) or the part is failed
     * @throws IllegalArgumentException if the line or identity is refused; the part is failed
     */
    public void append(String canonicalLine, RecordIdentity identity) throws IOException {
        if (failed || closed != null) {
            throw new IllegalStateException(failed ? "The part has failed" : "The part is already finished");
        }
        try {
            if (identity == null) {
                throw new IllegalArgumentException("A record identity is missing");
            }
            byte[] line = encode(canonicalLine);
            if (!fits(line.length)) {
                throw new LimitExceeded();
            }
            if (lastId != null && identity.compareInArchiveOrder(lastId) <= 0) {
                throw new IllegalArgumentException("Identities must increase strictly within a part");
            }
            openIfNeeded();
            dataOut.write(line);
            dataOut.write('\n');
            String sidecarLine = "{\"id\":" + identity.json() + ",\"h\":\"" + RecordHasher.hash(line) + "\",\"n\":"
                    + (CanonicalFormat.SIDECAR_FIRST_LINE_NUMBER + records) + "}\n";
            sidecarOut.write(sidecarLine.getBytes(StandardCharsets.UTF_8));
            if (firstId == null) {
                firstId = identity;
            }
            lastId = identity;
            records++;
            uncompressedBytes += line.length + 1L;
        } catch (LimitExceeded e) {
            throw new IllegalStateException("The record does not fit in this part: roll to the next part first");
        } catch (IOException | RuntimeException e) {
            failed = true;
            throw e;
        }
    }

    private static final class LimitExceeded extends RuntimeException {
        LimitExceeded() {
            super(null, null, false, false);
        }
    }

    private static byte[] encode(String line) {
        if (line == null || line.isEmpty()) {
            throw new IllegalArgumentException("A record line cannot be empty");
        }
        if (line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("A record line must not contain CR or LF");
        }
        if (line.charAt(0) == '﻿') {
            throw new IllegalArgumentException("A record line must not start with a BOM");
        }
        try {
            ByteBuffer bytes = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(line));
            byte[] out = new byte[bytes.remaining()];
            bytes.get(out);
            return out;
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("A record line is not valid UTF-8 text (unpaired surrogate)");
        }
    }

    private void openIfNeeded() throws IOException {
        if (dataTemp != null) {
            return;
        }
        TempObject data = storage.openTempWrite(dataKey);
        dataTemp = data;
        sidecarTemp = storage.openTempWrite(sidecarKey);
        dataOut = compress(dataTemp);
        sidecarOut = compress(sidecarTemp);
    }

    private OutputStream compress(TempObject temp) throws IOException {
        ZstdOutputStream zstd = new ZstdOutputStream(temp, limits.zstdLevel());
        zstd.setChecksum(true);
        return new BufferedOutputStream(zstd, 1 << 16);
    }

    public long records() {
        return records;
    }

    public long uncompressedBytes() {
        return uncompressedBytes;
    }

    public boolean isFailed() {
        return failed;
    }

    /**
     * Ends both frames and closes both temps. Nothing is visible under the final keys yet.
     *
     * @throws IllegalStateException if the part is failed or has no record
     */
    public ClosedPart finish() throws IOException {
        if (failed) {
            throw new IllegalStateException("The part has failed");
        }
        if (closed != null) {
            return closed;
        }
        if (records == 0) {
            throw new IllegalStateException("A part has at least one record; an object with no records writes no part");
        }
        try {
            dataOut.close();
            sidecarOut.close();
            closed = new ClosedPart(partNo, dataKey, sidecarKey, dataTemp.tempKey(), sidecarTemp.tempKey(), dataTemp.size(),
                    dataTemp.sha256(), sidecarTemp.size(), sidecarTemp.sha256(), records, uncompressedBytes, firstId, lastId);
            return closed;
        } catch (IOException | RuntimeException e) {
            failed = true;
            throw e;
        }
    }

    /** Publishes the data file, then the sidecar, each under its final key (never overwriting). */
    public PartInfo publish() throws IOException {
        if (failed) {
            throw new IllegalStateException("The part has failed");
        }
        if (closed == null) {
            throw new IllegalStateException("Finish the part before publishing it");
        }
        if (published) {
            throw new IllegalStateException("The part is already published");
        }
        try {
            ObjectInfo data = storage.publish(dataTemp);
            ObjectInfo sidecar = storage.publish(sidecarTemp);
            if (!data.sha256().equals(closed.dataSha256()) || data.size() != closed.dataBytes()
                    || !sidecar.sha256().equals(closed.sidecarSha256()) || sidecar.size() != closed.sidecarBytes()) {
                throw new IOException("A published part differs from the part that was written");
            }
            // The size of the file as the storage reports it now (the full hash check is T11's CHECKSUMS); with the local
            // storage head() also reads the file to hash it.
            requireSizeOnDisk(data.key(), closed.dataBytes());
            requireSizeOnDisk(sidecar.key(), closed.sidecarBytes());
            published = true;
            return new PartInfo(partNo, data.key(), layout.relative(data.key()), data.size(), data.sha256(), sidecar.key(),
                    layout.relative(sidecar.key()), sidecar.size(), sidecar.sha256(), records, uncompressedBytes, firstId,
                    lastId);
        } catch (IOException | RuntimeException e) {
            failed = true;
            throw e;
        }
    }

    private void requireSizeOnDisk(String key, long expected) throws IOException {
        if (storage.head(key).map(info -> info.size() != expected).orElse(true)) {
            throw new IOException("The published file " + key + " does not have the size on disk that was written ("
                    + expected + " bytes)");
        }
    }

    /**
     * Releases the part: closes the streams and removes the temp files of a part that was never finished. The temps of a
     * finished part are kept (it may be recorded as PUBLISHING); settle it with {@link PartSettler#settle} or remove them
     * with {@link PartSettler#discardUnpublished}. Safe to repeat.
     */
    public void abort() throws IOException {
        if (released) {
            return;
        }
        released = true;
        IOException first = null;
        for (OutputStream out : new OutputStream[] {dataOut, sidecarOut}) {
            first = quietly(out, first);
        }
        first = quietly(dataTemp, first);
        first = quietly(sidecarTemp, first);
        // A finished part may already be recorded as PUBLISHING: its temps are the only way to complete it (PartSettler),
        // so they stay. Only a part that never finished has its temps removed.
        if (closed == null) {
            if (dataTemp != null) {
                first = deleteTemp(dataTemp, first);
            }
            if (sidecarTemp != null) {
                first = deleteTemp(sidecarTemp, first);
            }
        }
        if (first != null) {
            throw first;
        }
    }

    private IOException quietly(OutputStream stream, IOException first) {
        if (stream == null) {
            return first;
        }
        try {
            stream.close();
        } catch (IOException | RuntimeException e) {
            // a failed or half-written stream: its temp is removed below
        }
        return first;
    }

    private IOException deleteTemp(TempObject temp, IOException first) {
        try {
            storage.deleteTemp(temp.tempKey());
        } catch (IOException e) {
            if (first == null) {
                return e;
            }
            first.addSuppressed(e);
        }
        return first;
    }

    /** Same as {@link #abort()}: a part that was not published keeps its temps if it was finished. */
    @Override
    public void close() throws IOException {
        if (published) {
            released = true;
            return;
        }
        abort();
    }
}
