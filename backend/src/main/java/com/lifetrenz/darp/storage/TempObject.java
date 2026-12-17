package com.lifetrenz.darp.storage;

import java.io.OutputStream;

/**
 * An object being written under a temp name. Write the bytes, then {@link #close()}; only a closed temp can be
 * published. Size and SHA-256 are computed over the exact bytes written (for a compressed part that is the compressed
 * stream: plan T09, docs 06 section 6).
 */
public abstract class TempObject extends OutputStream {

    /** The final key this object will be published under. */
    public abstract String key();

    /** Where the bytes are written now. Record it before publishing so a later run can find or remove it. */
    public abstract String tempKey();

    /** Bytes written so far. */
    public abstract long size();

    /** SHA-256 (lower-case hex) of the bytes written; available once closed. */
    public abstract String sha256();

    public abstract boolean isClosed();

    /** True once a write, flush or fsync failed. A failed temp can never be published; remove it with deleteTemp. */
    public abstract boolean isFailed();
}
