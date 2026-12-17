package com.lifetrenz.darp.archivewriter;

import com.lifetrenz.darp.archiveformat.RecordIdentity;

/**
 * A published part: its data file and identity sidecar. {@code dataBytes} and {@code dataSha256} are of the stored
 * (compressed) file; {@code uncompressedBytes} counts the line bytes including line feeds. Relative keys are relative to
 * the execution folder and are what the manifest and {@code checksums.sha256} use.
 */
public record PartInfo(int partNo, String dataKey, String dataRelativeKey, long dataBytes, String dataSha256,
                       String sidecarKey, String sidecarRelativeKey, long sidecarBytes, String sidecarSha256,
                       long records, long uncompressedBytes, RecordIdentity firstId, RecordIdentity lastId) {

    public PartInfo {
        Missing.check(dataKey, "dataKey");
        Missing.check(dataRelativeKey, "dataRelativeKey");
        Missing.check(dataSha256, "dataSha256");
        Missing.check(sidecarKey, "sidecarKey");
        Missing.check(sidecarRelativeKey, "sidecarRelativeKey");
        Missing.check(sidecarSha256, "sidecarSha256");
        Missing.check(firstId, "firstId");
        Missing.check(lastId, "lastId");
    }
}
