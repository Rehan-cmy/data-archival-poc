package com.lifetrenz.darp.registry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Resolves storage roots and proves they exist and are writable (plan T03). */
public final class StorageRoots {

    private static final Logger LOG = LoggerFactory.getLogger(StorageRoots.class);
    private static final int WARN_LENGTH = 100;

    private StorageRoots() {
    }

    /** Absolute normalised path; relative roots resolve against the base directory. No disk access. */
    public static Path resolve(Path baseDir, String root) {
        return baseDir.resolve(root).toAbsolutePath().normalize();
    }

    /** Creates the directory if missing and probes it with a temporary file that is removed again. */
    public static Path prepare(Path baseDir, String name, String root) {
        Path path = resolve(baseDir, root);
        try {
            Files.createDirectories(path);
            Path probe = Files.createTempFile(path, ".darp-probe-", ".tmp");
            Files.delete(probe);
        } catch (IOException | RuntimeException e) {
            throw new ConnectionsConfigException("Storage location '" + name + "' root '" + path
                    + "' does not exist or is not writable (" + e.getClass().getSimpleName() + ")");
        }
        if (path.toString().length() > WARN_LENGTH) {
            LOG.warn("Storage location '{}' root is {} characters long; Windows paths over 260 may fail (plan 4.4)",
                    name, path.toString().length());
        }
        return path;
    }
}
