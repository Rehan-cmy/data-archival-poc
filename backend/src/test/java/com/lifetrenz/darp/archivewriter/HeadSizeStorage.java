package com.lifetrenz.darp.archivewriter;

import com.lifetrenz.darp.storage.ArchiveStorage;
import com.lifetrenz.darp.storage.ObjectInfo;
import com.lifetrenz.darp.storage.TempObject;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/** Test storage: head() reports a wrong size for keys that end with a given text (a file that is not what was published). */
final class HeadSizeStorage implements ArchiveStorage {

    private final ArchiveStorage real;
    private final String keySuffix;
    private final long delta;

    HeadSizeStorage(ArchiveStorage real, String keySuffix, long delta) {
        this.real = real;
        this.keySuffix = keySuffix;
        this.delta = delta;
    }

    @Override
    public Optional<ObjectInfo> head(String key) throws IOException {
        Optional<ObjectInfo> info = real.head(key);
        if (info.isPresent() && key.endsWith(keySuffix)) {
            return Optional.of(new ObjectInfo(key, info.get().size() + delta, info.get().sha256()));
        }
        return info;
    }

    @Override
    public TempObject openTempWrite(String key) throws IOException {
        return real.openTempWrite(key);
    }

    @Override
    public TempObject reopenTemp(String tempKey, String key) throws IOException {
        return real.reopenTemp(tempKey, key);
    }

    @Override
    public ObjectInfo publish(TempObject temp) throws IOException {
        return real.publish(temp);
    }

    @Override
    public InputStream open(String key) throws IOException {
        return real.open(key);
    }

    @Override
    public boolean exists(String key) throws IOException {
        return real.exists(key);
    }

    @Override
    public List<String> list(String prefix) throws IOException {
        return real.list(prefix);
    }

    @Override
    public boolean deleteTemp(String tempKey) throws IOException {
        return real.deleteTemp(tempKey);
    }

    @Override
    public int deleteTemps(String prefix) throws IOException {
        return real.deleteTemps(prefix);
    }

    @Override
    public OptionalLong freeSpace() throws IOException {
        return real.freeSpace();
    }
}
