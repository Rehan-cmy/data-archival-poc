package com.lifetrenz.darp.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Archive storage on a local (NTFS or POSIX) directory (plan 4.4).
 *
 * <ul>
 *   <li>Content goes to a temp file in the same directory, is forced to disk, closed, then published with a plain
 *       {@link Files#move} (never ATOMIC_MOVE: on Windows that silently overwrites).</li>
 *   <li>Publish and delete are retried 3 times (50, 150, 400 ms) on AccessDenied or a sharing violation (antivirus).</li>
 *   <li>Directory fsync is skipped on Windows; POSIX permissions (0700 directories, 0600 files) apply only when the
 *       file system has the posix attribute view.</li>
 *   <li>Every resolved path is compared by {@code toRealPath()} with the root, so a key cannot escape it.</li>
 * </ul>
 *
 * <p>Known limits (assumption: confirm with the plan's author): "publish twice fails" is atomic on Windows (NTFS
 * refuses a move onto an existing file), which is the plan's target; on POSIX the JDK's plain move checks and then
 * renames, so two truly concurrent publishers of one key can overwrite each other. Only the directory that holds the
 * file is synced after a publish, not newly created ancestors (on Windows durability relies on the NTFS journal).</p>
 */
public final class LocalArchiveStorage implements ArchiveStorage {

    private static final Logger LOG = LoggerFactory.getLogger(LocalArchiveStorage.class);
    private static final long[] RETRY_DELAYS_MS = {50, 150, 400};
    private static final int WARN_ROOT_LENGTH = 100;
    private static final int BUFFER_SIZE = 64 * 1024;

    private final Path root;
    private final boolean posix;
    private final Sleeper sleeper;
    private final DirectorySyncer directorySyncer;
    private final Mover mover;
    private final ChannelOpener channelOpener;

    public LocalArchiveStorage(Path root) throws IOException {
        this(root, Sleeper.real(), DirectorySyncer.platformDefault(), Files::move);
    }

    LocalArchiveStorage(Path root, Sleeper sleeper, DirectorySyncer directorySyncer, Mover mover)
            throws IOException {
        this(root, sleeper, directorySyncer, mover, LocalArchiveStorage::openForWrite);
    }

    /** The extra seam lets a test make writes, flushes or fsyncs fail; the default opens the file for writing. */
    LocalArchiveStorage(Path root, Sleeper sleeper, DirectorySyncer directorySyncer, Mover mover,
            ChannelOpener channelOpener) throws IOException {
        this.mover = mover;
        this.channelOpener = channelOpener;
        this.posix = root.getFileSystem().supportedFileAttributeViews().contains("posix");
        this.sleeper = sleeper;
        this.directorySyncer = directorySyncer;
        Files.createDirectories(root, directoryAttributes());
        this.root = root.toRealPath();
        if (this.root.toString().length() > WARN_ROOT_LENGTH) {
            LOG.warn("Archive root is {} characters long; Windows paths over 260 may fail (plan 4.4)",
                    this.root.toString().length());
        }
    }

    @Override
    public TempObject openTempWrite(String key) throws IOException {
        Path target = resolve(ArchiveKeys.segments(key));
        Path parent = target.getParent();
        if (Files.exists(target)) {
            throw new ArchiveKeyExistsException(key);
        }
        createDirectories(parent);
        Path temp = Files.createTempFile(parent, ".t-", ArchiveKeys.TEMP_SUFFIX, fileAttributes());
        try {
            String tempKey = relativeKey(temp);
            ArchiveKeys.tempSegments(tempKey); // the temp of every valid key must be reopenable and deletable later
            return new LocalTemp(key, tempKey, temp, channelOpener.open(temp));
        } catch (IOException | RuntimeException e) {
            try {
                deleteTemp(temp);
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    @Override
    public TempObject reopenTemp(String tempKey, String key) throws IOException {
        Path temp = resolve(ArchiveKeys.tempSegments(tempKey));
        Path target = resolve(ArchiveKeys.segments(key));
        if (!temp.getParent().equals(target.getParent())) {
            throw new InvalidArchiveKeyException("Temp key is not in the directory of the key it is published under");
        }
        if (!Files.isRegularFile(temp, LinkOption.NOFOLLOW_LINKS)) {
            throw new ArchiveKeyNotFoundException(tempKey);
        }
        return new LocalTemp(key, tempKey, temp, Files.size(temp), sha256Of(temp));
    }

    @Override
    public ObjectInfo publish(TempObject object) throws IOException {
        if (!(object instanceof LocalArchiveStorage.LocalTemp temp) || temp.owner() != this) {
            throw new IllegalArgumentException("The temp object was not created by this storage");
        }
        if (temp.isFailed()) {
            throw new IllegalStateException("The temp object failed while it was written and cannot be published; "
                    + "remove it with deleteTemp");
        }
        if (!temp.isClosed()) {
            throw new IllegalStateException("Close the temp object before publishing it");
        }
        Path target = resolve(ArchiveKeys.segments(temp.key()));
        if (Files.exists(target)) {
            throw new ArchiveKeyExistsException(temp.key());
        }
        long onDisk = Files.size(temp.path());
        if (onDisk != temp.size()) {
            throw new IOException("The temp file has " + onDisk + " bytes on disk but " + temp.size()
                    + " were written (size mismatch); it is not published and is kept as evidence");
        }
        move(temp.path(), target, temp.key());
        try {
            directorySyncer.sync(target.getParent());
        } catch (IOException e) {
            LOG.warn("Directory sync after publish failed ({}); the file is published", e.getClass().getSimpleName());
        }
        return new ObjectInfo(temp.key(), temp.size(), temp.sha256());
    }

    @Override
    public Optional<ObjectInfo> head(String key) throws IOException {
        Path path = resolve(ArchiveKeys.segments(key));
        if (!Files.isRegularFile(path)) {
            return Optional.empty();
        }
        try {
            return Optional.of(new ObjectInfo(key, Files.size(path), sha256Of(path)));
        } catch (NoSuchFileException e) {
            return Optional.empty();
        }
    }

    @Override
    public boolean deleteTemp(String tempKey) throws IOException {
        Path temp = resolve(ArchiveKeys.tempSegments(tempKey));
        if (!Files.isRegularFile(temp, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        return deleteTemp(temp);
    }

    @Override
    public OptionalLong freeSpace() throws IOException {
        return OptionalLong.of(Files.getFileStore(root).getUsableSpace());
    }

    @Override
    public InputStream open(String key) throws IOException {
        Path path = resolve(ArchiveKeys.segments(key));
        if (!Files.isRegularFile(path)) {
            throw new ArchiveKeyNotFoundException(key);
        }
        try {
            return Files.newInputStream(path);
        } catch (NoSuchFileException e) {
            throw new ArchiveKeyNotFoundException(key);
        }
    }

    @Override
    public boolean exists(String key) {
        return Files.isRegularFile(resolve(ArchiveKeys.segments(key)));
    }

    @Override
    public List<String> list(String prefix) throws IOException {
        return files(prefix, false);
    }

    @Override
    public int deleteTemps(String prefix) throws IOException {
        int removed = 0;
        for (String key : files(prefix, true)) {
            if (deleteTemp(root.resolve(key))) {
                removed++;
            }
        }
        return removed;
    }

    /** Deletes a temp file, clearing the read-only flag first (Windows refuses to delete a read-only file). */
    boolean deleteTemp(Path temp) throws IOException {
        return withRetry(() -> {
            clearReadOnly(temp);
            return Files.deleteIfExists(temp);
        });
    }

    // ---- internals -------------------------------------------------------------------------------------------

    private Path resolve(List<String> segments) {
        Path path = root;
        for (String segment : segments) {
            path = path.resolve(segment);
        }
        path = path.normalize();
        if (!path.startsWith(root)) {
            throw new InvalidArchiveKeyException("Archive key resolves outside the archive root");
        }
        Path existing = path;
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        try {
            if (existing == null || !existing.toRealPath().startsWith(root)) {
                throw new InvalidArchiveKeyException("Archive key resolves outside the archive root");
            }
        } catch (IOException e) {
            throw new InvalidArchiveKeyException("Archive key cannot be resolved inside the archive root");
        }
        return path;
    }

    private List<String> files(String prefix, boolean temps) throws IOException {
        Path dir = resolve(ArchiveKeys.prefixSegments(prefix));
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<String> keys = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> p.getFileName().toString().endsWith(ArchiveKeys.TEMP_SUFFIX) == temps)
                    .forEach(p -> keys.add(root.relativize(p).toString().replace('\\', '/')));
        }
        keys.sort(null);
        return keys;
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256Of(Path path) throws IOException {
        MessageDigest digest = newDigest();
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private String relativeKey(Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }

    private void createDirectories(Path dir) throws IOException {
        try {
            Files.createDirectories(dir, directoryAttributes());
        } catch (FileAlreadyExistsException e) {
            throw new IOException("A parent of the key is an existing file", e);
        }
    }

    /** Plain move (no ATOMIC_MOVE, no REPLACE_EXISTING): an existing target fails with FileAlreadyExistsException. */
    private void move(Path temp, Path target, String key) throws IOException {
        try {
            withRetry(() -> {
                mover.move(temp, target);
                return true;
            });
        } catch (FileAlreadyExistsException e) {
            throw new ArchiveKeyExistsException(key);
        }
    }

    /** A temp file written through a buffer; size and SHA-256 are computed over the bytes as they are written. */
    private final class LocalTemp extends TempObject {
        private final String key;
        private final String tempKey;
        private final Path path;
        private final FileChannel channel;
        private final MessageDigest digest = newDigest();
        private final byte[] buffer = new byte[BUFFER_SIZE];
        private int buffered;
        private long size;
        private String sha256;
        private boolean closed;
        /** Set by the first failed write, flush, fsync or channel close. A failed temp is never published. */
        private boolean failed;

        LocalTemp(String key, String tempKey, Path path, FileChannel channel) {
            this.key = key;
            this.tempKey = tempKey;
            this.path = path;
            this.channel = channel;
        }

        /** A temp found on disk: already closed, size and hash read from the file. */
        LocalTemp(String key, String tempKey, Path path, long size, String sha256) {
            this.key = key;
            this.tempKey = tempKey;
            this.path = path;
            this.channel = null;
            this.size = size;
            this.sha256 = sha256;
            this.closed = true;
        }

        LocalArchiveStorage owner() {
            return LocalArchiveStorage.this;
        }

        Path path() {
            return path;
        }

        @Override
        public String key() {
            return key;
        }

        @Override
        public String tempKey() {
            return tempKey;
        }

        @Override
        public synchronized long size() {
            return size;
        }

        @Override
        public synchronized String sha256() {
            if (failed) {
                throw new IllegalStateException("The temp object failed while it was written; it has no valid SHA-256");
            }
            if (!closed) {
                throw new IllegalStateException("The SHA-256 is available once the temp object is closed");
            }
            return sha256;
        }

        @Override
        public synchronized boolean isClosed() {
            return closed;
        }

        @Override
        public synchronized boolean isFailed() {
            return failed;
        }

        @Override
        public synchronized void write(int b) throws IOException {
            ensureWritable();
            try {
                if (buffered == buffer.length) {
                    flushBuffer();
                }
            } catch (IOException e) {
                failed = true;
                throw e;
            }
            buffer[buffered++] = (byte) b;
            digest.update((byte) b);
            size++;
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) throws IOException {
            ensureWritable();
            java.util.Objects.checkFromIndexSize(off, len, b.length);
            try {
                if (len >= buffer.length) {
                    flushBuffer();
                    digest.update(b, off, len);
                    size += len;
                    writeFully(ByteBuffer.wrap(b, off, len));
                    return;
                }
                if (len > buffer.length - buffered) {
                    flushBuffer();
                }
            } catch (IOException e) {
                failed = true;
                throw e;
            }
            digest.update(b, off, len);
            size += len;
            System.arraycopy(b, off, buffer, buffered, len);
            buffered += len;
        }

        /**
         * Flushes, forces the bytes to disk and closes the channel. If any of those fails the temp is marked failed
         * (it can never be published) and the first failure is thrown. Closing a temp that already failed only
         * releases the file and does not throw again, so try-with-resources keeps the original failure.
         */
        @Override
        public synchronized void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            IOException failure = null;
            if (!failed) {
                try {
                    flushBuffer();
                    channel.force(true);
                } catch (IOException e) {
                    failed = true;
                    failure = e;
                }
            }
            try {
                channel.close();
            } catch (IOException e) {
                failed = true;
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
            if (!failed) {
                sha256 = HexFormat.of().formatHex(digest.digest());
            }
            if (failure != null) {
                throw failure;
            }
        }

        private void ensureWritable() throws IOException {
            if (closed) {
                throw new IOException("The temp object is closed");
            }
            if (failed) {
                throw new IOException("The temp object failed earlier and accepts no more bytes");
            }
        }

        private void flushBuffer() throws IOException {
            if (buffered > 0) {
                writeFully(ByteBuffer.wrap(buffer, 0, buffered));
                buffered = 0;
            }
        }

        private void writeFully(ByteBuffer out) throws IOException {
            while (out.hasRemaining()) {
                channel.write(out);
            }
        }
    }

    /** The publish move. A seam so tests can simulate an antivirus lock; the default is a plain Files.move. */
    @FunctionalInterface
    interface Mover {
        void move(Path source, Path target) throws IOException;
    }

    /** Opens a temp file for writing. A seam so tests can inject write, flush and fsync failures. */
    @FunctionalInterface
    interface ChannelOpener {
        FileChannel open(Path temp) throws IOException;
    }

    private static FileChannel openForWrite(Path temp) throws IOException {
        return FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    private interface IoAction {
        boolean run() throws IOException;
    }

    private boolean withRetry(IoAction action) throws IOException {
        for (int attempt = 0;; attempt++) {
            try {
                return action.run();
            } catch (FileAlreadyExistsException e) {
                throw e;
            } catch (FileSystemException e) {
                if (!retryable(e) || attempt >= RETRY_DELAYS_MS.length) {
                    throw e;
                }
                try {
                    sleeper.sleep(RETRY_DELAYS_MS[attempt]);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    InterruptedIOException io = new InterruptedIOException("Interrupted while retrying");
                    io.addSuppressed(e);
                    throw io;
                }
            }
        }
    }

    private static boolean retryable(FileSystemException e) {
        if (e instanceof AccessDeniedException) {
            return true;
        }
        // The sharing-violation text is localised on non-English Windows, so on Windows any file-system error that is
        // not a definite answer (exists, missing, wrong type) is retried too.
        if (Platform.isWindows() && !(e instanceof NoSuchFileException) && !(e instanceof NotDirectoryException)
                && !(e instanceof DirectoryNotEmptyException)) {
            return true;
        }
        String reason = e.getReason();
        return reason != null && reason.toLowerCase(java.util.Locale.ROOT).contains("being used by another process");
    }

    private static void clearReadOnly(Path path) throws IOException {
        try {
            Files.setAttribute(path, "dos:readonly", false);
        } catch (UnsupportedOperationException | IllegalArgumentException | NoSuchFileException e) {
            // no DOS attribute view (POSIX), or already gone: nothing to clear
        }
    }

    private FileAttribute<?>[] directoryAttributes() {
        return posix
                ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))}
                : new FileAttribute<?>[0];
    }

    private FileAttribute<?>[] fileAttributes() {
        return posix
                ? new FileAttribute<?>[] {PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                : new FileAttribute<?>[0];
    }
}
