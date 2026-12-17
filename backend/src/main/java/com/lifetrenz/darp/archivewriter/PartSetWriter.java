package com.lifetrenz.darp.archivewriter;

import com.lifetrenz.darp.archiveformat.RecordIdentity;
import com.lifetrenz.darp.storage.ArchiveStorage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * All parts of one object in one execution: rolls to the next part before a limit would be exceeded, publishes each
 * full part, and gives a record larger than the byte limit a part of its own. A record is never split. If anything fails
 * the open part is discarded and never published; parts that were already published stay (a published file is never
 * removed) and are listed by {@link #published()}. An object with no records writes no part.
 *
 * <p>Two-phase publish (TDD 6.2): a full part is first finished (both files closed under temp names), then the
 * {@link PublishingStep} is called with its {@link ClosedPart}, and only if that returns normally is the part published.
 * T10 saves the PUBLISHING row in the step. If the step or the publish fails, the set is failed and the finished part is
 * available from {@link #unsettled()} with its temps kept, so the caller can {@link PartSettler#settle} it from the saved
 * row (or {@link PartSettler#discardUnpublished} it). Identities must increase strictly across the whole object.</p>
 */
public final class PartSetWriter {

    /** What the caller must do for a finished part before it is published (T10: commit PUBLISHING with the ClosedPart). */
    @FunctionalInterface
    public interface PublishingStep {
        void beforePublish(ClosedPart part) throws IOException;
    }

    private final ArchiveStorage storage;
    private final ArchiveLayout layout;
    private final String objectFolder;
    private final PartLimits limits;
    /**
     * Where a restarted run continues: the next part number, the records already in published parts of this object, and
     * the last identity of the last published part. {@link #fromStart()} is the default (part 1, nothing before).
     */
    public record Resume(int nextPartNo, long recordsBefore, RecordIdentity lastId) {
        public Resume {
            if (nextPartNo < 1 || recordsBefore < 0) {
                throw new IllegalArgumentException("A resume point needs a part number of at least 1 and no negative count");
            }
            boolean fresh = nextPartNo == 1 && recordsBefore == 0 && lastId == null;
            boolean continued = nextPartNo > 1 && recordsBefore >= nextPartNo - 1 && lastId != null;
            if (!fresh && !continued) {
                throw new IllegalArgumentException("A resume point is either the start (part 1, no records, no last id) or "
                        + "after published parts (part above 1, at least one record per part, a last id)");
            }
        }

        public static Resume fromStart() {
            return new Resume(1, 0, null);
        }
    }

    private final PublishingStep step;
    private long recordsWritten;
    private final List<PartInfo> published = new ArrayList<>();
    private ClosedPart unsettled;
    private RecordIdentity lastIdentity;
    private PartWriter current;
    private int nextPartNo;
    private boolean failed;
    private boolean finished;

    public PartSetWriter(ArchiveStorage storage, ArchiveLayout layout, String objectFolder, PartLimits limits,
            PublishingStep step) {
        this(storage, layout, objectFolder, limits, step, Resume.fromStart());
    }

    public PartSetWriter(ArchiveStorage storage, ArchiveLayout layout, String objectFolder, PartLimits limits,
            PublishingStep step, Resume resume) {
        Missing.check(resume, "resume point");
        this.nextPartNo = resume.nextPartNo();
        this.recordsWritten = resume.recordsBefore();
        this.lastIdentity = resume.lastId();
        this.storage = storage;
        this.layout = layout;
        this.objectFolder = objectFolder;
        this.limits = limits;
        this.step = Objects.requireNonNull(step, "The publishing step is required");
    }

    public void append(String canonicalLine, RecordIdentity identity) throws IOException {
        requireUsable();
        try {
            if (identity == null) {
                throw new IllegalArgumentException("A record identity is missing");
            }
            if (lastIdentity != null && identity.compareInArchiveOrder(lastIdentity) <= 0) {
                throw new IllegalArgumentException("Identities must increase strictly within an object");
            }
            if (current != null && !current.accepts(canonicalLine)) {
                roll();
            }
            if (current == null) {
                current = new PartWriter(storage, layout, objectFolder, nextPartNo++, limits);
            }
            current.append(canonicalLine, identity);
            lastIdentity = identity;
            recordsWritten++;
        } catch (IOException | RuntimeException e) {
            failed = true;
            discard(e);
            throw e;
        }
    }

    /** Publishes the open part, if any, and returns every part of the object in order (empty if no record came). */
    public List<PartInfo> finish() throws IOException {
        requireUsable();
        try {
            if (current != null) {
                roll();
            }
        } catch (IOException | RuntimeException e) {
            failed = true;
            discard(e);
            throw e;
        }
        finished = true;
        return List.copyOf(published);
    }

    /** Discards the open part. Published parts stay. Safe to repeat. */
    public void abort() throws IOException {
        failed = true;
        PartWriter open = current;
        current = null;
        if (open != null) {
            open.abort();
        }
    }

    public List<PartInfo> published() {
        return List.copyOf(published);
    }

    /**
     * The part that was finished but not confirmed published (the step or the publish failed), or null. Its temps are
     * kept; settle it from its saved PUBLISHING row or discard it.
     */
    public ClosedPart unsettled() {
        return unsettled;
    }

    /** Records of this object so far: those before the resume point plus those appended by this writer. */
    public long recordsWritten() {
        return recordsWritten;
    }

    public boolean isFailed() {
        return failed;
    }

    private void requireUsable() {
        if (failed || finished) {
            throw new IllegalStateException(failed ? "The part set has failed or was aborted" : "The part set is finished");
        }
    }

    private void roll() throws IOException {
        PartWriter writer = current;
        ClosedPart closed = writer.finish();
        unsettled = closed;
        step.beforePublish(closed);
        PartInfo info = writer.publish();
        published.add(info);
        unsettled = null;
        current = null;
        writer.close();
    }

    private void discard(Throwable cause) {
        PartWriter open = current;
        current = null;
        if (open != null) {
            try {
                open.abort();
            } catch (IOException e) {
                cause.addSuppressed(e);
            }
        }
    }
}
