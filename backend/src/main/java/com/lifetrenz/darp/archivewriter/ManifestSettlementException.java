package com.lifetrenz.darp.archivewriter;

import java.io.IOException;

/**
 * manifest.json or checksums.sha256 could not be finished from the recorded values: a published file is not the recorded
 * one, or the manifest is missing and cannot be rebuilt byte for byte. Nothing is overwritten or removed. Messages carry
 * file names only.
 */
public final class ManifestSettlementException extends IOException {

    public ManifestSettlementException(String message) {
        super(message);
    }
}
