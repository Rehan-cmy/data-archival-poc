package com.lifetrenz.darp.storage;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Makes a directory entry durable after a publish. A seam so tests can see when it runs. */
@FunctionalInterface
interface DirectorySyncer {

    void sync(Path directory) throws IOException;

    /**
     * Platform default. On Windows this does nothing: opening a directory throws AccessDeniedException there, and
     * durability relies on the NTFS journal (plan 4.4). Elsewhere the directory is opened and forced.
     */
    static DirectorySyncer platformDefault() {
        if (Platform.isWindows()) {
            return directory -> { };
        }
        return directory -> {
            try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
                channel.force(true);
            }
        };
    }
}
