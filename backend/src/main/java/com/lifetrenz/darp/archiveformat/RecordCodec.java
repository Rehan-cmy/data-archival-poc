package com.lifetrenz.darp.archiveformat;

/** Native record to canonical JSON line and back (TDD 5 "RecordCodec"). A line never contains a line feed. */
public interface RecordCodec<R> {

    /** The canonical line, without the line feed. */
    String encode(R record);

    /** Reads a canonical line; {@code encode(decode(line))} equals the line. */
    R decode(String line);
}
