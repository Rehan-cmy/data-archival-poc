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
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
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

    public LocalArchiveStorage(Path root) throws IOException {
        this(root, Sleeper.real(), DirectorySyncer.platformDefault(), Files::move);
    }

    LocalArchiveStorage(Path root, Sleeper sleeper, DirectorySyncer directorySyncer, Mover mover)
            throws IOException {
        this.mover = mover;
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
    public void publish(String key, InputStream content) throws IOException {
        Path target = resolve(ArchiveKeys.segments(key));
        Path parent = target.getParent();
        if (Files.exists(target)) {
            throw new ArchiveKeyExistsException(key);
        }
        createDirectories(parent);
        Path temp = Files.createTempFile(parent, ".t-", ArchiveKeys.TEMP_SUFFIX, fileAttributes());
        try {
            write(temp, content);
            move(temp, target, key);
        } catch (IOException | RuntimeException e) {
            try {
                deleteTemp(temp);
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
        try {
            directorySyncer.sync(parent);
        } catch (IOException e) {
            LOG.warn("Directory sync after publish failed ({}); the file is published", e.getClass().getSimpleName());
        }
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
    public boolean delete(String key) throws IOException {
        Path path = resolve(ArchiveKeys.segments(key));
        if (!Files.isRegularFile(path)) {
            return false;
        }
        return withRetry(() -> {
            clearReadOnly(path);
            return Files.deleteIfExists(path);
        });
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

    private void createDirectories(Path dir) throws IOException {
        try {
            Files.createDirectories(dir, directoryAttributes());
        } catch (FileAlreadyExistsException e) {
            throw new IOException("A parent of the key is an existing file", e);
        }
    }

    private static void write(Path temp, InputStream content) throws IOException {
        try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = content.read(buffer)) >= 0) {
                ByteBuffer out = ByteBuffer.wrap(buffer, 0, read);
                while (out.hasRemaining()) {
                    channel.write(out);
                }
            }
            channel.force(true);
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

    /** The publish move. A seam so tests can simulate an antivirus lock; the default is a plain Files.move. */
    @FunctionalInterface
    interface Mover {
        void move(Path source, Path target) throws IOException;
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
