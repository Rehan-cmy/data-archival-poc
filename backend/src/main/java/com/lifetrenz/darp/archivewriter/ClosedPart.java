package com.lifetrenz.darp.archivewriter;

import com.lifetrenz.darp.archiveformat.RecordIdentity;

/**
 * A part that is completely written and closed but not yet published. This is what the caller records as PUBLISHING
 * (TDD 6.2 two-phase publish): the final keys, the temp keys, the sizes and the SHA-256 values it expects after
 * publishing, and the counters and identities of the part. It holds everything {@link PartSettler} needs, so a new
 * process can rebuild it from its saved PUBLISHING row.
 */
public record ClosedPart(int partNo, String dataKey, String sidecarKey, String dataTempKey, String sidecarTempKey,
                         long dataBytes, String dataSha256, long sidecarBytes, String sidecarSha256, long records,
                         long uncompressedBytes, RecordIdentity firstId, RecordIdentity lastId) {

    public ClosedPart {
        Missing.check(dataKey, "dataKey");
        Missing.check(sidecarKey, "sidecarKey");
        Missing.check(dataTempKey, "dataTempKey");
        Missing.check(sidecarTempKey, "sidecarTempKey");
        Missing.check(dataSha256, "dataSha256");
        Missing.check(sidecarSha256, "sidecarSha256");
        Missing.check(firstId, "firstId");
        Missing.check(lastId, "lastId");
    }
}
