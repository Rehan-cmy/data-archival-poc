package com.lifetrenz.darp.archivewriter;

import com.lifetrenz.darp.storage.ArchiveStorage;

/** Test helper: a part set whose required PUBLISHING step does nothing. */
final class PartSetWriters {

    private PartSetWriters() {
    }

    static PartSetWriter open(ArchiveStorage storage, ArchiveLayout layout, String folder, PartLimits limits) {
        return new PartSetWriter(storage, layout, folder, limits, closed -> { });
    }
}
