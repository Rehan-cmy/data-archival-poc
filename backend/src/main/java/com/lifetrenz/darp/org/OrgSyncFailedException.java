package com.lifetrenz.darp.org;

/** HTTP 502: the sync ran and failed; the FAILED run (with this text) is stored and nothing partial was kept. */
public class OrgSyncFailedException extends RuntimeException {
    private final long runId;

    public OrgSyncFailedException(long runId, String message) {
        super(message);
        this.runId = runId;
    }

    public long runId() {
        return runId;
    }
}
