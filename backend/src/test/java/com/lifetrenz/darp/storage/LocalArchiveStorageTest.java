package com.lifetrenz.darp.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalArchiveStorageTest extends ArchiveStorageContract {

    private static final String KEY = "env=local/exec=000001/part-0001.jsonl";

    @TempDir
    Path tmp;

    private Path newRoot() throws IOException {
        return Files.createTempDirectory(tmp, "archive-");
    }

    @Override
    protected ArchiveStorage newStorage() throws IOException {
        return new LocalArchiveStorage(newRoot());
    }

    @Override
    protected boolean guaranteesConcurrentFirstWins() {
        return !posix(tmp); // POSIX plain Files.move is check-then-rename (see LocalArchiveStorage javadoc)
    }

    private static boolean posix(Path p) {
        return p.getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    // ---- retries (plan 4.4: 3 retries at 50/150/400 ms on AccessDenied or a sharing violation) ----------------

    @Test
    void publishRetriesAfterAccessDeniedWithTheSpecifiedPauses() throws IOException {
        Path root = newRoot();
        List<Long> pauses = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        LocalArchiveStorage storage = new LocalArchiveStorage(root, pauses::add, dir -> { }, (from, to) -> {
            if (calls.incrementAndGet() <= 2) {
                throw new AccessDeniedException(from.toString());
            }
            Files.move(from, to);
        });

        storage.publish(KEY, bytes("x\n"));

        assertThat(pauses).containsExactly(50L, 150L);
        assertThat(storage.readAll(KEY)).isEqualTo(bytes("x\n"));
    }

    @Test
    void publishGivesUpAfterThreeRetriesAndCleansTheTempFile() throws IOException {
        Path root = newRoot();
        List<Long> pauses = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        LocalArchiveStorage storage = new LocalArchiveStorage(root, pauses::add, dir -> { }, (from, to) -> {
            calls.incrementAndGet();
            throw new AccessDeniedException(from.toString());
        });

        assertThatThrownBy(() -> storage.publish(KEY, bytes("x\n"))).isInstanceOf(AccessDeniedException.class);

        assertThat(pauses).containsExactly(50L, 150L, 400L);
        assertThat(calls.get()).isEqualTo(4);
        assertThat(storage.exists(KEY)).isFalse();
        assertThat(storage.deleteTemps("")).isZero();
    }

    @Test
    void aSharingViolationIsRetriedButOtherFileSystemErrorsAreNot() throws IOException {
        Path root = newRoot();
        List<Long> pauses = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        LocalArchiveStorage sharing = new LocalArchiveStorage(root, pauses::add, dir -> { }, (from, to) -> {
            if (calls.incrementAndGet() == 1) {
                throw new FileSystemException(from.toString(), null,
                        "The process cannot access the file because it is being used by another process");
            }
            Files.move(from, to);
        });
        sharing.publish(KEY, bytes("x\n"));
        assertThat(pauses).containsExactly(50L);

        pauses.clear();
        LocalArchiveStorage other = new LocalArchiveStorage(newRoot(), pauses::add, dir -> { }, (from, to) -> {
            throw new java.nio.file.NoSuchFileException(from.toString());
        });
        assertThatThrownBy(() -> other.publish(KEY, bytes("x\n"))).isInstanceOf(java.nio.file.NoSuchFileException.class);
        assertThat(pauses).isEmpty();
    }

    @Test
    void onWindowsALocalisedSharingViolationIsRetriedToo() throws IOException {
        assumeTrue(Platform.isWindows(), "Windows only: the reason text is localised there");
        List<Long> pauses = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        LocalArchiveStorage storage = new LocalArchiveStorage(newRoot(), pauses::add, dir -> { }, (from, to) -> {
            if (calls.incrementAndGet() == 1) {
                throw new FileSystemException(from.toString(), null, "Der Prozess kann nicht auf die Datei zugreifen");
            }
            Files.move(from, to);
        });

        storage.publish(KEY, bytes("x\n"));

        assertThat(pauses).containsExactly(50L);
    }

    @Test
    void aTargetThatAppearsAfterThePreCheckStillFailsWithKeyExistsAndKeepsTheFirstFile() throws IOException {
        Path root = newRoot();
        LocalArchiveStorage storage = new LocalArchiveStorage(root, millis -> { }, dir -> { }, (from, to) -> {
            Files.write(to, bytes("winner\n")); // another publisher got there between the check and the move
            Files.move(from, to);
        });

        assertThatThrownBy(() -> storage.publish(KEY, bytes("loser\n"))).isInstanceOf(ArchiveKeyExistsException.class);

        assertThat(Files.readAllBytes(root.resolve(KEY))).isEqualTo(bytes("winner\n"));
        assertThat(storage.deleteTemps("")).isZero();
    }

    @Test
    void anInterruptedRetryStopsWithAnInterruptedIoExceptionAndKeepsTheFlag() throws IOException {
        LocalArchiveStorage storage = new LocalArchiveStorage(newRoot(), millis -> {
            throw new InterruptedException();
        }, dir -> { }, (from, to) -> {
            throw new AccessDeniedException(from.toString());
        });

        try {
            assertThatThrownBy(() -> storage.publish(KEY, bytes("x\n"))).isInstanceOf(java.io.InterruptedIOException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    // ---- Windows rules ---------------------------------------------------------------------------------------

    @Test
    void deleteTempsClearsTheReadOnlyFlagBeforeDeleting() throws IOException {
        Path root = newRoot();
        LocalArchiveStorage storage = new LocalArchiveStorage(root);
        Path dir = Files.createDirectories(root.resolve("a"));
        Path temp = Files.createFile(dir.resolve(".t-leftover.darp-tmp"));
        assumeTrue(Files.getFileAttributeView(temp, java.nio.file.attribute.DosFileAttributeView.class) != null,
                "needs the DOS attribute view (Windows)");
        Files.setAttribute(temp, "dos:readonly", true);

        assertThat(storage.deleteTemps("a")).isEqualTo(1);

        assertThat(temp).doesNotExist();
    }

    @Test
    void deleteTempClearsTheReadOnlyFlagOfOneTemp() throws IOException {
        Path root = newRoot();
        LocalArchiveStorage storage = new LocalArchiveStorage(root);
        TempObject temp = storage.openTempWrite("a/ro.jsonl");
        temp.close();
        Path file = root.resolve(temp.tempKey());
        assumeTrue(Files.getFileAttributeView(file, java.nio.file.attribute.DosFileAttributeView.class) != null,
                "needs the DOS attribute view (Windows)");
        Files.setAttribute(file, "dos:readonly", true);

        assertThat(storage.deleteTemp(temp.tempKey())).isTrue();

        assertThat(file).doesNotExist();
    }

    @Test
    void deleteTempsRemovesOnlyTempFiles() throws IOException {
        Path root = newRoot();
        LocalArchiveStorage storage = new LocalArchiveStorage(root);
        storage.publish("a/keep.jsonl", bytes("x\n"));
        Files.createFile(root.resolve("a").resolve(".t-one.darp-tmp"));
        Files.createFile(root.resolve("a").resolve(".t-two.darp-tmp"));

        assertThat(storage.deleteTemps("")).isEqualTo(2);
        assertThat(storage.list("")).containsExactly("a/keep.jsonl");
    }

    @Test
    void listHidesTempFiles() throws IOException {
        Path root = newRoot();
        LocalArchiveStorage storage = new LocalArchiveStorage(root);
        storage.publish("a/real.jsonl", bytes("x\n"));
        Files.createFile(root.resolve("a").resolve(".t-half.darp-tmp"));

        assertThat(storage.list("")).containsExactly("a/real.jsonl");
    }

    @Test
    void theDirectorySyncRunsOnTheParentAfterPublishAndItsFailureDoesNotUndoThePublish() throws IOException {
        Path root = newRoot();
        List<Path> synced = new ArrayList<>();
        LocalArchiveStorage storage = new LocalArchiveStorage(root, millis -> { }, dir -> {
            synced.add(dir);
            throw new IOException("sync failed");
        }, Files::move);

        assertThatCode(() -> storage.publish(KEY, bytes("x\n"))).doesNotThrowAnyException();

        assertThat(synced).hasSize(1);
        assertThat(synced.get(0).endsWith("exec=000001")).isTrue();
        assertThat(storage.readAll(KEY)).isEqualTo(bytes("x\n"));
    }

    @Test
    void thePlatformDirectorySyncNeverThrowsForAnExistingDirectory() throws IOException {
        assertThatCode(() -> DirectorySyncer.platformDefault().sync(newRoot())).doesNotThrowAnyException();
    }

    // ---- POSIX rules (skipped where the posix attribute view does not exist) ---------------------------------

    @Test
    void posixPermissionsAre0700ForDirectoriesAnd0600ForFiles() throws IOException {
        Path root = newRoot();
        assumeTrue(posix(root), "posix attribute view not available");
        LocalArchiveStorage storage = new LocalArchiveStorage(root);

        storage.publish(KEY, bytes("x\n"));

        for (Path dir : List.of(root, root.resolve("env=local"), root.resolve("env=local/exec=000001"))) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(dir))).as(dir.toString())
                    .isEqualTo("rwx------");
        }
        Set<PosixFilePermission> file = Files.getPosixFilePermissions(root.resolve(KEY));
        assertThat(PosixFilePermissions.toString(file)).isEqualTo("rw-------");
    }

    // ---- root and path guard ---------------------------------------------------------------------------------

    @Test
    void aMissingRootIsCreated() throws IOException {
        Path root = tmp.resolve("not").resolve("yet");

        LocalArchiveStorage storage = new LocalArchiveStorage(root);
        storage.publish("a/x.jsonl", bytes("x\n"));

        assertThat(root.resolve("a").resolve("x.jsonl")).exists();
    }

    @Test
    void publishedFilesLiveUnderTheRootAtTheKeyPath() throws IOException {
        Path root = newRoot();
        LocalArchiveStorage storage = new LocalArchiveStorage(root);

        storage.publish(KEY, bytes("x\n"));

        assertThat(root.resolve("env=local").resolve("exec=000001").resolve("part-0001.jsonl")).hasBinaryContent(bytes("x\n"));
    }

    @Test
    void aSymbolicLinkInsideTheRootCannotLeadOutOfIt() throws IOException {
        Path root = newRoot();
        Path outside = Files.createDirectories(newRoot().resolve("outside"));
        Path link = root.resolve("link");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            // Windows without the symlink privilege: a directory junction needs none and is followed the same way.
            assumeTrue(makeJunction(link, outside), "cannot create a symbolic link or junction here");
        }
        try {
            LocalArchiveStorage storage = new LocalArchiveStorage(root);

            assertThatThrownBy(() -> storage.publish("link/escaped.jsonl", bytes("x\n")))
                    .isInstanceOf(InvalidArchiveKeyException.class);
            assertThat(outside.resolve("escaped.jsonl")).doesNotExist();
        } finally {
            Files.deleteIfExists(link); // removes the link itself, never the target; keeps @TempDir cleanup simple
        }
    }

    private static boolean makeJunction(Path link, Path target) {
        if (!Platform.isWindows()) {
            return false;
        }
        try {
            Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            if (!p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0 && Files.isDirectory(link);
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
