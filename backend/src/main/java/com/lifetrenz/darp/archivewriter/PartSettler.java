package com.lifetrenz.darp.archivewriter;

import com.lifetrenz.darp.storage.ArchiveKeyExistsException;
import com.lifetrenz.darp.storage.ArchiveKeyNotFoundException;
import com.lifetrenz.darp.storage.ArchiveStorage;
import com.lifetrenz.darp.storage.ObjectInfo;
import com.lifetrenz.darp.storage.TempObject;
import java.io.IOException;
import java.util.Optional;

/**
 * Settles a part from its PUBLISHING record (TDD 6.2): for each of the two files, a final key that is present with the
 * recorded size and SHA-256 is done; a final key that is missing is published from its temp, if the temp still has the
 * recorded size and SHA-256; anything else is refused with {@link PartSettlementException} and nothing is changed or
 * removed. Both files are checked before either is published, so a part with one bad file publishes nothing. Running it
 * again on a settled part changes nothing and returns the same {@link PartInfo}. It needs only the saved record and a
 * storage object, so it works after a restart.
 */
public final class PartSettler {

    private PartSettler() {
    }

    public static PartInfo settle(ArchiveStorage storage, ArchiveLayout layout, ClosedPart part) throws IOException {
        Missing.check(storage, "storage");
        Missing.check(layout, "layout");
        Missing.check(part, "part");
        Step data = inspect(storage, "data file", part.dataKey(), part.dataTempKey(), part.dataBytes(), part.dataSha256());
        Step sidecar = inspect(storage, "sidecar", part.sidecarKey(), part.sidecarTempKey(), part.sidecarBytes(),
                part.sidecarSha256());
        data.complete(storage);
        sidecar.complete(storage);
        return new PartInfo(part.partNo(), part.dataKey(), layout.relative(part.dataKey()), part.dataBytes(),
                part.dataSha256(), part.sidecarKey(), layout.relative(part.sidecarKey()), part.sidecarBytes(),
                part.sidecarSha256(), part.records(), part.uncompressedBytes(), part.firstId(), part.lastId());
    }

    /**
     * Removes the temps of a part that will not be published (cancel, or a failed PUBLISHING record). A published file is
     * never touched; a temp that is already gone is not an error.
     */
    public static void discardUnpublished(ArchiveStorage storage, ClosedPart part) throws IOException {
        storage.deleteTemp(part.dataTempKey());
        storage.deleteTemp(part.sidecarTempKey());
    }

    private static Step inspect(ArchiveStorage storage, String what, String key, String tempKey, long bytes, String sha256)
            throws IOException {
        Optional<ObjectInfo> published = storage.head(key);
        if (published.isPresent()) {
            requireSame(what, key, published.get(), bytes, sha256, "is published but is not the file that was written");
            return new Step(what, key, bytes, sha256, null);
        }
        TempObject temp;
        try {
            temp = storage.reopenTemp(tempKey, key);
        } catch (ArchiveKeyNotFoundException e) {
            throw new PartSettlementException("The " + what + " " + key + " is not published and its temp file " + tempKey
                    + " is missing");
        }
        if (temp.size() != bytes || !sha256.equals(temp.sha256())) {
            throw new PartSettlementException("The temp file " + tempKey + " of the " + what
                    + " differs from the recorded size or SHA-256; it is kept as evidence");
        }
        return new Step(what, key, bytes, sha256, temp);
    }

    private static void requireSame(String what, String key, ObjectInfo info, long bytes, String sha256, String problem)
            throws PartSettlementException {
        if (info.size() != bytes || !sha256.equals(info.sha256())) {
            throw new PartSettlementException("The " + what + " " + key + " " + problem + " (size or SHA-256 differs); it is "
                    + "kept as evidence");
        }
    }

    private record Step(String what, String key, long bytes, String sha256, TempObject temp) {

        void complete(ArchiveStorage storage) throws IOException {
            if (temp == null) {
                return;
            }
            ObjectInfo info;
            try {
                info = storage.publish(temp);
            } catch (ArchiveKeyExistsException e) {
                // another settle got there first: accept it only if it is the right file
                info = storage.head(key).orElseThrow(() -> e);
            }
            requireSame(what, key, info, bytes, sha256, "was published but is not the file that was recorded");
            Optional<ObjectInfo> onDisk = storage.head(key);
            if (onDisk.isEmpty() || onDisk.get().size() != bytes) {
                throw new PartSettlementException("The " + what + " " + key + " was published but its size on disk is not "
                        + bytes + " bytes");
            }
        }
    }
}
