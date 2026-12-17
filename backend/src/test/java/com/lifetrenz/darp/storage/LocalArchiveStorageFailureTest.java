package com.lifetrenz.darp.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Failure handling of {@link LocalArchiveStorage} (T08 review items 2 and 5, plus the free-space check): a temp whose
 * write, flush or fsync failed can never be published; publish compares the real file size; the temp of any valid
 * final key can be reopened and deleted.
 */
class LocalArchiveStorageFailureTest {

    private static final String KEY = "env=local/exec=000001/part-0001.jsonl";

    @TempDir
    Path tmp;

    /** A channel that forwards to a real one and fails writes or fsync on demand. */
    static final class FailingChannel extends FileChannel {
        private final FileChannel inner;
        volatile boolean failWrites;
        volatile boolean failForce;

        FailingChannel(FileChannel inner) {
            this.inner = inner;
        }

        @Override
        public int write(ByteBuffer src) throws IOException {
            if (failWrites) {
                throw new IOException("disk full (injected by the test)");
            }
            return inner.write(src);
        }

        @Override
        public void force(boolean metaData) throws IOException {
            if (failForce) {
                throw new IOException("fsync failed (injected by the test)");
            }
            inner.force(metaData);
        }

        @Override
        public int read(ByteBuffer dst) throws IOException {
            return inner.read(dst);
        }

        @Override
        public long read(ByteBuffer[] dsts, int offset, int length) throws IOException {
            return inner.read(dsts, offset, length);
        }

        @Override
        public long write(ByteBuffer[] srcs, int offset, int length) throws IOException {
            if (failWrites) {
                throw new IOException("disk full (injected by the test)");
            }
            return inner.write(srcs, offset, length);
        }

        @Override
        public long position() throws IOException {
            return inner.position();
        }

        @Override
        public FileChannel position(long newPosition) throws IOException {
            inner.position(newPosition);
            return this;
        }

        @Override
        public long size() throws IOException {
            return inner.size();
        }

        @Override
        public FileChannel truncate(long size) throws IOException {
            inner.truncate(size);
            return this;
        }

        @Override
        public long transferTo(long position, long count, WritableByteChannel target) throws IOException {
            return inner.transferTo(position, count, target);
        }

        @Override
        public long transferFrom(ReadableByteChannel src, long position, long count) throws IOException {
            return inner.transferFrom(src, position, count);
        }

        @Override
        public int read(ByteBuffer dst, long position) throws IOException {
            return inner.read(dst, position);
        }

        @Override
        public int write(ByteBuffer src, long position) throws IOException {
            if (failWrites) {
                throw new IOException("disk full (injected by the test)");
            }
            return inner.write(src, position);
        }

        @Override
        public MappedByteBuffer map(MapMode mode, long position, long size) throws IOException {
            return inner.map(mode, position, size);
        }

        @Override
        public FileLock lock(long position, long size, boolean shared) throws IOException {
            return inner.lock(position, size, shared);
        }

        @Override
        public FileLock tryLock(long position, long size, boolean shared) throws IOException {
            return inner.tryLock(position, size, shared);
        }

        @Override
        protected void implCloseChannel() throws IOException {
            inner.close();
        }
    }

    private record Fixture(LocalArchiveStorage storage, Path root, AtomicReference<FailingChannel> channel) {
        FailingChannel failing() {
            return channel.get();
        }
    }

    private Fixture fixture() throws IOException {
        Path root = Files.createTempDirectory(tmp, "archive-");
        AtomicReference<FailingChannel> holder = new AtomicReference<>();
        LocalArchiveStorage storage = new LocalArchiveStorage(root, millis -> { }, dir -> { }, Files::move, path -> {
            FailingChannel channel = new FailingChannel(
                    FileChannel.open(path, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING));
            holder.set(channel);
            return channel;
        });
        return new Fixture(storage, root, holder);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static void closeIgnoringFailure(TempObject temp) {
        try {
            temp.close();
        } catch (IOException expected) {
            // a failed temp may report its failure again on close; what matters is that it cannot be published
        }
    }

    // ---- item 2: a failed temp can never be published --------------------------------------------------------

    @Test
    void aWriteThatFailsMarksTheTempFailedAndItCanNeverBePublished() throws IOException {
        Fixture f = fixture();
        TempObject temp = f.storage().openTempWrite(KEY);
        f.failing().failWrites = true;

        assertThatThrownBy(() -> temp.write(new byte[200_000])).isInstanceOf(IOException.class);
        closeIgnoringFailure(temp);

        assertThat(temp.isFailed()).isTrue();
        assertThatThrownBy(() -> f.storage().publish(temp)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("failed");
        assertThatThrownBy(temp::sha256).isInstanceOf(IllegalStateException.class);
        assertThat(f.storage().exists(KEY)).isFalse();
        assertThat(f.storage().list("")).isEmpty();
    }

    @Test
    void aFailedTempRejectsFurtherWritesAndIsStillRemovedByDeleteTempWithItsChannelClosed() throws IOException {
        Fixture f = fixture();
        TempObject temp = f.storage().openTempWrite(KEY);
        f.failing().failWrites = true;
        assertThatThrownBy(() -> temp.write(new byte[200_000])).isInstanceOf(IOException.class);
        f.failing().failWrites = false; // the disk recovers; the temp stays failed

        assertThatThrownBy(() -> temp.write(bytes("more\n"))).isInstanceOf(IOException.class);
        closeIgnoringFailure(temp);

        assertThat(f.failing().isOpen()).isFalse();
        assertThat(f.storage().deleteTemp(temp.tempKey())).isTrue();
        assertThat(f.root().resolve(temp.tempKey())).doesNotExist();
    }

    @Test
    void aFlushThatFailsDuringCloseMarksTheTempFailedAndItCanNeverBePublished() throws IOException {
        Fixture f = fixture();
        TempObject temp = f.storage().openTempWrite(KEY);
        temp.write(bytes("small and buffered\n")); // nothing reaches the disk until close
        f.failing().failWrites = true;

        assertThatThrownBy(temp::close).isInstanceOf(IOException.class);

        assertThat(temp.isFailed()).isTrue();
        assertThatThrownBy(() -> f.storage().publish(temp)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(temp::sha256).isInstanceOf(IllegalStateException.class);
        assertThat(f.storage().exists(KEY)).isFalse();
        assertThat(f.failing().isOpen()).isFalse();
    }

    @Test
    void anFsyncThatFailsDuringCloseMarksTheTempFailedAndItCanNeverBePublished() throws IOException {
        Fixture f = fixture();
        TempObject temp = f.storage().openTempWrite(KEY);
        temp.write(bytes("data\n"));
        f.failing().failForce = true;

        assertThatThrownBy(temp::close).isInstanceOf(IOException.class);

        assertThat(temp.isFailed()).isTrue();
        assertThatThrownBy(() -> f.storage().publish(temp)).isInstanceOf(IllegalStateException.class);
        assertThat(f.storage().exists(KEY)).isFalse();
    }

    @Test
    void aSuccessfulTempIsNotFailed() throws IOException {
        Fixture f = fixture();
        TempObject temp = f.storage().openTempWrite(KEY);
        temp.write(bytes("fine\n"));
        temp.close();

        assertThat(temp.isFailed()).isFalse();
        assertThat(f.storage().publish(temp).size()).isEqualTo(5);
    }

    // ---- item 2: publish compares the real file size ------------------------------------------------------------

    @Test
    void publishRefusesATempWhoseFileOnDiskIsShorterThanTheTempSize() throws IOException {
        Fixture f = fixture();
        TempObject temp = f.storage().openTempWrite(KEY);
        temp.write(bytes("0123456789\n"));
        temp.close();
        try (FileChannel channel = FileChannel.open(f.root().resolve(temp.tempKey()), StandardOpenOption.WRITE)) {
            channel.truncate(4);
        }

        assertThatThrownBy(() -> f.storage().publish(temp)).isInstanceOf(IOException.class)
                .isNotInstanceOf(ArchiveKeyExistsException.class).hasMessageContaining("size");

        assertThat(f.storage().exists(KEY)).isFalse();
        assertThat(f.root().resolve(temp.tempKey())).exists(); // kept as evidence
    }

    @Test
    void publishRefusesATempWhoseFileOnDiskIsLongerThanTheTempSize() throws IOException {
        Fixture f = fixture();
        TempObject temp = f.storage().openTempWrite(KEY);
        temp.write(bytes("abc\n"));
        temp.close();
        Files.write(f.root().resolve(temp.tempKey()), bytes("extra"), StandardOpenOption.APPEND);

        assertThatThrownBy(() -> f.storage().publish(temp)).isInstanceOf(IOException.class)
                .isNotInstanceOf(ArchiveKeyExistsException.class).hasMessageContaining("size");

        assertThat(f.storage().exists(KEY)).isFalse();
    }

    // ---- item 5: the limit is on the final key; its temp can always be reopened and deleted ---------------------

    @Test
    void theTempOfAFinalKeyOfExactly120CharactersCanBeReopenedPublishedAndDeleted() throws IOException {
        Fixture f = fixture();
        String key = "d".repeat(50) + "/" + "e".repeat(67) + "/x";
        assertThat(key).hasSize(120);
        TempObject temp = f.storage().openTempWrite(key);
        temp.write(bytes("{\"id\":1}\n"));
        temp.close();
        String tempKey = temp.tempKey();
        assertThat(tempKey.length()).as("the temp key is longer than the 120-character final key").isGreaterThan(120);

        TempObject reopened = f.storage().reopenTemp(tempKey, key);

        assertThat(reopened.sha256()).isEqualTo(temp.sha256());
        assertThat(f.storage().deleteTemp(tempKey)).isTrue();
        assertThat(f.storage().deleteTemp(tempKey)).isFalse();

        TempObject again = f.storage().openTempWrite(key);
        again.write(bytes("{\"id\":2}\n"));
        again.close();
        assertThat(f.storage().publish(again).key()).isEqualTo(key);
        assertThat(f.storage().readAll(key)).isEqualTo(bytes("{\"id\":2}\n"));
        assertThat(f.storage().deleteTemps("")).isZero();
    }

    @Test
    void aLeftoverTempOfALongKeyIsFoundAndRemovedByDeleteTemps() throws IOException {
        Fixture f = fixture();
        String key = "d".repeat(50) + "/" + "e".repeat(67) + "/x";
        TempObject temp = f.storage().openTempWrite(key);
        temp.close();

        assertThat(f.storage().deleteTemps("")).isEqualTo(1);
        assertThat(f.root().resolve(temp.tempKey())).doesNotExist();
    }

    @Test
    void aFinalKeyOf121CharactersIsStillRefused() throws IOException {
        Fixture f = fixture();
        String key = "d".repeat(50) + "/" + "e".repeat(68) + "/x";
        assertThat(key).hasSize(121);

        assertThatThrownBy(() -> f.storage().openTempWrite(key)).isInstanceOf(InvalidArchiveKeyException.class)
                .hasMessageContaining("121 characters").hasMessageContaining("limit is 120");
    }

    @Test
    void theTempKeyRuleAcceptsTheLongestTempNameBehindTheLongestDirectoryOfAValidKey() {
        String longestName = ".t-" + "9".repeat(20) + ArchiveKeys.TEMP_SUFFIX; // Long.toUnsignedString has 20 digits at most
        String directory = "d".repeat(118); // a valid final key needs at least "/x" after it: 118 + 2 = 120

        assertThat(ArchiveKeys.tempSegments(directory + "/" + longestName)).hasSize(2);
    }

    @Test
    void theTempKeyRuleRefusesADirectoryNoValidFinalKeyCouldHaveAndANameNoStorageWouldMake() {
        String name = ".t-123" + ArchiveKeys.TEMP_SUFFIX;

        assertThatThrownBy(() -> ArchiveKeys.tempSegments("d".repeat(119) + "/" + name))
                .isInstanceOf(InvalidArchiveKeyException.class);
        assertThatThrownBy(() -> ArchiveKeys.tempSegments("a/.t-" + "9".repeat(21) + ArchiveKeys.TEMP_SUFFIX))
                .isInstanceOf(InvalidArchiveKeyException.class);
        assertThatThrownBy(() -> ArchiveKeys.tempSegments("a/part-0001.jsonl")).isInstanceOf(InvalidArchiveKeyException.class);
    }

    // ---- free space is the usable space, not the total ----------------------------------------------------------

    @Test
    void freeSpaceIsTheUsableSpaceOfTheFileStoreNotTheTotalSpace() throws IOException {
        Path root = Files.createTempDirectory(tmp, "archive-");
        LocalArchiveStorage storage = new LocalArchiveStorage(root);
        FileStore store = Files.getFileStore(root.toRealPath());

        long free = storage.freeSpace().orElseThrow();

        assertThat(free).as("not the total space of the volume").isLessThan(store.getTotalSpace());
        assertThat(Math.abs(free - store.getUsableSpace())).as("close to the usable space")
                .isLessThan(256L * 1024 * 1024);
    }
}
