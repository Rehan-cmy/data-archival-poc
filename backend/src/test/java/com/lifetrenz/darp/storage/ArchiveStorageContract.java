package com.lifetrenz.darp.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.ArrayList;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Reusable contract for every {@link ArchiveStorage} backend (plan T08). A backend's test class extends this and
 * supplies a fresh, empty storage in {@link #newStorage()}. Only the interface is used here.
 */
public abstract class ArchiveStorageContract {

    private static final String KEY = "env=local/exec=000001/part-0001.jsonl";

    /** A fresh, empty storage for one test. */
    protected abstract ArchiveStorage newStorage() throws IOException;

    protected static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void publishingTwiceFailsAndKeepsTheFirstFile() throws IOException {
        ArchiveStorage storage = newStorage();
        storage.publish(KEY, bytes("first\n"));

        assertThatThrownBy(() -> storage.publish(KEY, bytes("second\n")))
                .isInstanceOf(ArchiveKeyExistsException.class);

        assertThat(storage.readAll(KEY)).isEqualTo(bytes("first\n"));
    }

    @Test
    void publishedBytesComeBackUnchangedIncludingCarriageReturnsAndBinary() throws IOException {
        ArchiveStorage storage = newStorage();
        byte[] content = {0, 13, 10, (byte) 0xEF, (byte) 0xBB, (byte) 0xBF, (byte) 0xFF, 10, 13};

        storage.publish("a/binary.bin", content);

        assertThat(storage.readAll("a/binary.bin")).isEqualTo(content);
    }

    @Test
    void textWrittenThroughArchiveTextHasNoCarriageReturnBomOrPlatformLineSeparator() throws IOException {
        ArchiveStorage storage = newStorage();
        byte[] text = ArchiveText.lines(List.of("{\"id\":1}", "{\"name\":\"\u0645\u0631\u062d\u0628\u0627 \uD83D\uDE00\"}"));

        storage.publish("a/part.jsonl", text);

        byte[] stored = storage.readAll("a/part.jsonl");
        assertThat(ArchiveText.violations(stored)).isEmpty();
        assertThat(stored).doesNotContain((byte) '\r');
        assertThat(new String(stored, StandardCharsets.UTF_8)).isEqualTo("{\"id\":1}\n{\"name\":\"\u0645\u0631\u062d\u0628\u0627 \uD83D\uDE00\"}\n");
    }

    @Test
    void emptyContentIsPublishedAsAnEmptyFile() throws IOException {
        ArchiveStorage storage = newStorage();

        storage.publish("a/empty.jsonl", new byte[0]);

        assertThat(storage.exists("a/empty.jsonl")).isTrue();
        assertThat(storage.readAll("a/empty.jsonl")).isEmpty();
    }

    @Test
    void largeContentIsStreamedWithoutChange() throws IOException {
        ArchiveStorage storage = newStorage();
        byte[] content = new byte[3 * 1024 * 1024 + 17];
        for (int i = 0; i < content.length; i++) {
            content[i] = (byte) (i * 31);
        }

        storage.publish("a/large.bin", new ByteArrayInputStream(content));

        assertThat(storage.readAll("a/large.bin")).isEqualTo(content);
    }

    @Test
    void readingOrOpeningAMissingKeyFailsWithNotFound() throws IOException {
        ArchiveStorage storage = newStorage();

        assertThat(storage.exists("a/missing.jsonl")).isFalse();
        assertThatThrownBy(() -> storage.open("a/missing.jsonl")).isInstanceOf(ArchiveKeyNotFoundException.class);
        assertThatThrownBy(() -> storage.readAll("a/missing.jsonl")).isInstanceOf(ArchiveKeyNotFoundException.class);
    }

    @Test
    void aDirectoryIsNotAFile() throws IOException {
        ArchiveStorage storage = newStorage();
        storage.publish("a/b/file.jsonl", bytes("x\n"));

        assertThat(storage.exists("a/b")).isFalse();
        assertThatThrownBy(() -> storage.open("a/b")).isInstanceOf(ArchiveKeyNotFoundException.class);
        assertThatThrownBy(() -> storage.publish("a/b", bytes("y\n"))).isInstanceOf(ArchiveKeyExistsException.class);
    }

    @Test
    void aFileCannotBeUsedAsAParentDirectory() throws IOException {
        ArchiveStorage storage = newStorage();
        storage.publish("a/file.jsonl", bytes("x\n"));

        assertThatThrownBy(() -> storage.publish("a/file.jsonl/child.jsonl", bytes("y\n")))
                .isInstanceOf(IOException.class);
        assertThat(storage.readAll("a/file.jsonl")).isEqualTo(bytes("x\n"));
    }

    @Test
    void listReturnsSortedKeysUnderThePrefixOnly() throws IOException {
        ArchiveStorage storage = newStorage();
        storage.publish("env=local/exec=000002/part-0001.jsonl", bytes("2\n"));
        storage.publish("env=local/exec=000001/part-0002.jsonl", bytes("1b\n"));
        storage.publish("env=local/exec=000001/part-0001.jsonl", bytes("1a\n"));
        storage.publish("env=other/exec=000001/part-0001.jsonl", bytes("o\n"));

        assertThat(storage.list("env=local")).containsExactly(
                "env=local/exec=000001/part-0001.jsonl",
                "env=local/exec=000001/part-0002.jsonl",
                "env=local/exec=000002/part-0001.jsonl");
        assertThat(storage.list("")).hasSize(4);
        assertThat(storage.list("env=nothing")).isEmpty();
    }

    @Test
    void deleteRemovesAFileOnceAndReportsAMissingOne() throws IOException {
        ArchiveStorage storage = newStorage();
        storage.publish(KEY, bytes("x\n"));

        assertThat(storage.delete(KEY)).isTrue();
        assertThat(storage.exists(KEY)).isFalse();
        assertThat(storage.delete(KEY)).isFalse();
        assertThatCode(() -> storage.publish(KEY, bytes("again\n"))).doesNotThrowAnyException();
    }

    @Test
    void aFailedPublishLeavesNoFileAndNoTempFile() throws IOException {
        ArchiveStorage storage = newStorage();
        InputStream failing = new InputStream() {
            private int count;

            @Override
            public int read() throws IOException {
                if (count++ > 10) {
                    throw new IOException("boom");
                }
                return 'x';
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                throw new IOException("boom");
            }
        };

        assertThatThrownBy(() -> storage.publish(KEY, failing)).isInstanceOf(IOException.class);

        assertThat(storage.exists(KEY)).isFalse();
        assertThat(storage.list("")).isEmpty();
        assertThat(storage.deleteTemps("")).isZero();
        assertThatCode(() -> storage.publish(KEY, bytes("ok\n"))).doesNotThrowAnyException();
    }

    @Test
    void aSuccessfulPublishLeavesNoTempFile() throws IOException {
        ArchiveStorage storage = newStorage();

        storage.publish(KEY, bytes("x\n"));

        assertThat(storage.deleteTemps("")).isZero();
        assertThat(storage.list("")).containsExactly(KEY);
    }

    /** A backend that cannot promise first-wins under true concurrency (plain move on POSIX) returns false. */
    protected boolean guaranteesConcurrentFirstWins() {
        return true;
    }

    @Test
    void ofManyConcurrentPublishesOfOneKeyExactlyOneWins() throws Exception {
        assumeTrue(guaranteesConcurrentFirstWins(), "backend does not guarantee first-wins under concurrency");
        ArchiveStorage storage = newStorage();
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        AtomicInteger winners = new AtomicInteger();
        AtomicInteger losers = new AtomicInteger();
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                byte[] content = bytes("writer-" + i + "\n");
                Callable<Void> task = () -> {
                    try {
                        storage.publish(KEY, content);
                        winners.incrementAndGet();
                    } catch (ArchiveKeyExistsException e) {
                        losers.incrementAndGet();
                    }
                    return null;
                };
                futures.add(pool.submit(task));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(winners.get()).isEqualTo(1);
        assertThat(losers.get()).isEqualTo(threads - 1);
        assertThat(new String(storage.readAll(KEY), StandardCharsets.UTF_8)).startsWith("writer-");
        assertThat(storage.deleteTemps("")).isZero();
    }

    // ---- key rules (plan 4.4) --------------------------------------------------------------------------------

    @ParameterizedTest(name = "rejects key [{0}]")
    @ValueSource(strings = {
            "", "/a", "a/", "a//b", "a/../b", "../a", "a/./b", ".", "..",
            "a\\b", "c:/x", "a:b", "a*b", "a?b", "a\"b", "a<b", "a>b", "a|b",
            "name.", "dir./file", "a b", "name ", "dir /x", "x/y ", "UPPER", "Env=local/x", "caf\u00e9", "a\u0000b",
            "con", "prn", "aux", "nul", "com1", "com9", "lpt1", "lpt9",
            "a/con.txt", "nul.jsonl", "a/com5.part", "x/lpt3.tar.gz",
            "a/part.darp-tmp"})
    void invalidKeysAreRejectedByEveryOperation(String key) throws IOException {
        ArchiveStorage storage = newStorage();

        assertThatThrownBy(() -> storage.publish(key, bytes("x\n"))).isInstanceOf(InvalidArchiveKeyException.class);
        assertThatThrownBy(() -> storage.open(key)).isInstanceOf(InvalidArchiveKeyException.class);
        assertThatThrownBy(() -> storage.exists(key)).isInstanceOf(InvalidArchiveKeyException.class);
        assertThatThrownBy(() -> storage.delete(key)).isInstanceOf(InvalidArchiveKeyException.class);
        assertThat(storage.list("")).isEmpty();
    }

    @ParameterizedTest(name = "accepts key [{0}]")
    @ValueSource(strings = {
            "a", "env=local/cust=1/biz=11/site=111/obj=ipd.activity_audit/exec=000123/part-0001.jsonl.zst",
            "console", "com10", "lpt0", "comx", "a.b.c", ".hidden", "x-y_z=1", "0"})
    void validKeysAreAccepted(String key) throws IOException {
        ArchiveStorage storage = newStorage();

        storage.publish(key, bytes("x\n"));

        assertThat(storage.readAll(key)).isEqualTo(bytes("x\n"));
    }

    @ParameterizedTest(name = "rejects reserved name {0}")
    @ValueSource(strings = {"con", "prn", "aux", "nul", "com1", "com2", "com3", "com4", "com5", "com6", "com7",
            "com8", "com9", "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9"})
    void everyWindowsReservedNameIsRejectedAloneOrWithAnExtension(String name) throws IOException {
        ArchiveStorage storage = newStorage();

        assertThatThrownBy(() -> storage.publish(name, bytes("x\n"))).isInstanceOf(InvalidArchiveKeyException.class);
        assertThatThrownBy(() -> storage.publish("a/" + name + ".jsonl", bytes("x\n")))
                .isInstanceOf(InvalidArchiveKeyException.class);
    }

    @Test
    void theLengthLimitOf120CoversTheWholeKey() throws IOException {
        ArchiveStorage storage = newStorage();
        String ok = ("a".repeat(59) + "/" + "b".repeat(60));
        String tooLong = ("a".repeat(60) + "/" + "b".repeat(60));
        assertThat(ok).hasSize(120);
        assertThat(tooLong).hasSize(121);

        assertThatCode(() -> storage.publish(ok, bytes("x\n"))).doesNotThrowAnyException();
        assertThatThrownBy(() -> storage.publish(tooLong, bytes("x\n"))).isInstanceOf(InvalidArchiveKeyException.class);
    }

    @Test
    void anInvalidPrefixIsRejectedByListAndDeleteTemps() throws IOException {
        ArchiveStorage storage = newStorage();

        assertThatThrownBy(() -> storage.list("../x")).isInstanceOf(InvalidArchiveKeyException.class);
        assertThatThrownBy(() -> storage.deleteTemps("a/nul")).isInstanceOf(InvalidArchiveKeyException.class);
    }
}
