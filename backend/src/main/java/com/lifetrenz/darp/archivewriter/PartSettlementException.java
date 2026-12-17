package com.lifetrenz.darp.archivewriter;

import java.io.IOException;

/**
 * A part could not be settled from its PUBLISHING record: a file is missing or is not the file that was recorded. The
 * files that exist are left as they are (evidence); the caller marks the part FAILED. Messages carry keys only.
 */
public final class PartSettlementException extends IOException {

    public PartSettlementException(String message) {
        super(message);
    }
}
