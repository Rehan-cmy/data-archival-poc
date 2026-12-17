package com.lifetrenz.darp.archivewriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lifetrenz.darp.archiveformat.RecordIdentity;
import com.lifetrenz.darp.storage.ArchiveStorage;
import com.lifetrenz.darp.storage.LocalArchiveStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Settling a part from its PUBLISHING record (TDD 6.2): the final key present with the expected size and SHA-256 is
 * done, a missing final key with a matching temp is published, anything else is refused with the evidence kept. Safe to run
 * any number of times, also from a new process.
 */
class PartSettlerTest {

    @TempDir
    Path root;
    LocalArchiveStorage storage;
    ArchiveLayout layout;

    @BeforeEach
    void setUp() throws IOException {
        storage = new LocalArchiveStorage(root);
        layout = ArchiveLayout.of("local", 1, 11, null, 3, 1);
    }

    Path file(String key) {
        return root.resolve(key.replace('/', java.io.File.separatorChar));
    }

    /** A finished part whose files are not published: the state right after PUBLISHING was recorded. */
    ClosedPart finished(ArchiveStorage with) throws IOException {
        try (PartWriter writer = new PartWriter(with, layout, PartWriterTest.OBJECT, 1, PartWriterTest.BIG)) {
            for (int i = 1; i <= 3; i++) {
                writer.append(PartWriterTest.line(i), RecordIdentity.ofPg((long) i));
            }
            return writer.finish();
        }
    }

    /** What a new process has: only the values saved in the database, not the writer or the storage object. */
    static ClosedPart fromRecord(ClosedPart saved) {
        return new ClosedPart(saved.partNo(), saved.dataKey(), saved.sidecarKey(), saved.dataTempKey(),
                saved.sidecarTempKey(), saved.dataBytes(), saved.dataSha256(), saved.sidecarBytes(), saved.sidecarSha256(),
                saved.records(), saved.uncompressedBytes(), RecordIdentity.ofPg(1L), RecordIdentity.ofPg(3L));
    }

    static ClosedPart with(ClosedPart c, String dataSha, long dataBytes, String sidecarSha, long sidecarBytes) {
        return new ClosedPart(c.partNo(), c.dataKey(), c.sidecarKey(), c.dataTempKey(), c.sidecarTempKey(), dataBytes,
                dataSha, sidecarBytes, sidecarSha, c.records(), c.uncompressedBytes(), c.firstId(), c.lastId());
    }

    private void assertPublishedAndValid(ClosedPart closed, PartInfo info) throws Exception {
        assertThat(storage.list("")).containsExactlyInAnyOrder(closed.dataKey(), closed.sidecarKey());
        assertThat(info.dataSha256()).isEqualTo(closed.dataSha256());
        assertThat(info.sidecarSha256()).isEqualTo(closed.sidecarSha256());
        assertThat(info.dataBytes()).isEqualTo(closed.dataBytes());
        assertThat(info.sidecarBytes()).isEqualTo(closed.sidecarBytes());
        assertThat(info.dataRelativeKey()).isEqualTo("data/activity_audit/part-000001.jsonl.zst");
        assertThat(info.records()).isEqualTo(3);
        assertThat(storage.head(closed.dataKey()).orElseThrow().sha256()).isEqualTo(closed.dataSha256());
        assertThat(storage.head(closed.sidecarKey()).orElseThrow().sha256()).isEqualTo(closed.sidecarSha256());
        ArchiveCheck.sidecarMatchesData(file(closed.dataKey()), file(closed.sidecarKey()));
        try (var walk = Files.walk(root)) {
            assertThat(walk.filter(p -> p.getFileName().toString().endsWith(".darp-tmp"))).isEmpty();
        }
    }

    @Test
    void nothingPublishedBothFilesArePublishedFromTheirTemps() throws Exception {
        ClosedPart closed = finished(storage);
        assertThat(storage.list("")).isEmpty();
        PartInfo info = PartSettler.settle(storage, layout, closed);
        assertPublishedAndValid(closed, info);
    }

    @Test
    void onlyTheDataFileIsPublishedOnlyTheSidecarIsPublished() throws Exception {
        ClosedPart closed = finished(storage);
        storage.publish(storage.reopenTemp(closed.dataTempKey(), closed.dataKey()));
        byte[] dataBefore = Files.readAllBytes(file(closed.dataKey()));
        PartInfo info = PartSettler.settle(storage, layout, closed);
        assertPublishedAndValid(closed, info);
        assertThat(Files.readAllBytes(file(closed.dataKey()))).as("the data file was not touched").isEqualTo(dataBefore);
    }

    @Test
    void onlyTheSidecarIsPublishedOnlyTheDataFileIsPublished() throws Exception {
        ClosedPart closed = finished(storage);
        storage.publish(storage.reopenTemp(closed.sidecarTempKey(), closed.sidecarKey()));
        assertPublishedAndValid(closed, PartSettler.settle(storage, layout, closed));
    }

    @Test
    void bothPublishedNothingChangesAndTheResultIsTheSame() throws Exception {
        ClosedPart closed = finished(storage);
        PartInfo first = PartSettler.settle(storage, layout, closed);
        byte[] data = Files.readAllBytes(file(closed.dataKey()));
        byte[] sidecar = Files.readAllBytes(file(closed.sidecarKey()));
        PartInfo again = PartSettler.settle(storage, layout, closed);
        assertThat(again).isEqualTo(first);
        assertThat(Files.readAllBytes(file(closed.dataKey()))).isEqualTo(data);
        assertThat(Files.readAllBytes(file(closed.sidecarKey()))).isEqualTo(sidecar);
        assertPublishedAndValid(closed, again);
    }

    @Test
    void runningItManyTimesIsSafe() throws Exception {
        ClosedPart closed = finished(storage);
        PartInfo last = null;
        for (int i = 0; i < 4; i++) {
            last = PartSettler.settle(storage, layout, closed);
        }
        assertPublishedAndValid(closed, last);
    }

    @Test
    void aTempThatIsMissingAndNothingPublishedIsRefusedAndNothingIsPublished() throws Exception {
        ClosedPart closed = finished(storage);
        assertThat(storage.deleteTemp(closed.sidecarTempKey())).isTrue();
        assertThatThrownBy(() -> PartSettler.settle(storage, layout, closed)).isInstanceOf(PartSettlementException.class)
                .hasMessageContaining("temp");
        assertThat(storage.list("")).as("the data file is not published when the part cannot be completed").isEmpty();
        assertThat(Files.isRegularFile(file(closed.dataTempKey()))).as("evidence kept").isTrue();
    }

    @Test
    void dataPublishedAndTheSidecarTempMissingIsRefused() throws Exception {
        ClosedPart closed = finished(storage);
        storage.publish(storage.reopenTemp(closed.dataTempKey(), closed.dataKey()));
        storage.deleteTemp(closed.sidecarTempKey());
        assertThatThrownBy(() -> PartSettler.settle(storage, layout, closed)).isInstanceOf(PartSettlementException.class);
        assertThat(storage.list("")).containsExactly(closed.dataKey());
    }

    @Test
    void aWrongHashOrSizeIsRefusedForEitherFileAndNothingIsPublished() throws Exception {
        ClosedPart closed = finished(storage);
        String other = "0".repeat(64);
        ClosedPart[] wrong = {with(closed, other, closed.dataBytes(), closed.sidecarSha256(), closed.sidecarBytes()),
                with(closed, closed.dataSha256(), closed.dataBytes() + 1, closed.sidecarSha256(), closed.sidecarBytes()),
                with(closed, closed.dataSha256(), closed.dataBytes(), other, closed.sidecarBytes()),
                with(closed, closed.dataSha256(), closed.dataBytes(), closed.sidecarSha256(), closed.sidecarBytes() - 1)};
        for (ClosedPart bad : wrong) {
            assertThatThrownBy(() -> PartSettler.settle(storage, layout, bad)).isInstanceOf(PartSettlementException.class)
                    .hasMessageNotContaining(other);
            assertThat(storage.list("")).as("neither file is published when one of them is wrong").isEmpty();
            assertThat(Files.isRegularFile(file(closed.dataTempKey()))).isTrue();
            assertThat(Files.isRegularFile(file(closed.sidecarTempKey()))).isTrue();
        }
        assertPublishedAndValid(closed, PartSettler.settle(storage, layout, closed));
    }

    @Test
    void aPublishedFileThatIsNotTheFileThatWasWrittenIsRefusedAndKept() throws Exception {
        ClosedPart closed = finished(storage);
        storage.publish(closed.dataKey(), new byte[] {1, 2, 3});
        assertThatThrownBy(() -> PartSettler.settle(storage, layout, closed)).isInstanceOf(PartSettlementException.class);
        assertThat(Files.readAllBytes(file(closed.dataKey()))).containsExactly(1, 2, 3);
        assertThat(storage.exists(closed.sidecarKey())).isFalse();
        assertThat(Files.isRegularFile(file(closed.sidecarTempKey()))).isTrue();
    }

    @Test
    void aTempThatWasChangedAfterItWasRecordedIsRefused() throws Exception {
        ClosedPart closed = finished(storage);
        Path temp = file(closed.sidecarTempKey());
        byte[] bytes = Files.readAllBytes(temp);
        bytes[bytes.length / 2] ^= 0x01;
        Files.write(temp, bytes);
        assertThatThrownBy(() -> PartSettler.settle(storage, layout, closed)).isInstanceOf(PartSettlementException.class);
        assertThat(storage.list("")).isEmpty();
    }

    @Test
    void afterARestartTheSavedRecordAndANewStorageObjectAreEnoughForEveryState() throws Exception {
        // state 1: crash after PUBLISHING was recorded, nothing published
        ClosedPart saved = finished(storage);
        LocalArchiveStorage restarted = new LocalArchiveStorage(root);
        PartInfo info = PartSettler.settle(restarted, layout, fromRecord(saved));
        assertPublishedAndValid(saved, info);
        // state 2: the process died between the two publishes
        ArchiveLayout second = ArchiveLayout.of("local", 1, 11, null, 3, 2);
        ClosedPart half;
        try (PartWriter writer = new PartWriter(storage, second, PartWriterTest.OBJECT, 1, PartWriterTest.BIG)) {
            for (int i = 1; i <= 3; i++) {
                writer.append(PartWriterTest.line(i), RecordIdentity.ofPg((long) i));
            }
            half = writer.finish();
        }
        storage.publish(storage.reopenTemp(half.dataTempKey(), half.dataKey()));
        LocalArchiveStorage again = new LocalArchiveStorage(root);
        PartInfo done = PartSettler.settle(again, second, fromRecord(half));
        assertThat(done.sidecarSha256()).isEqualTo(half.sidecarSha256());
        ArchiveCheck.sidecarMatchesData(file(half.dataKey()), file(half.sidecarKey()));
        // state 3: settled twice from yet another process
        assertThat(PartSettler.settle(new LocalArchiveStorage(root), second, fromRecord(half))).isEqualTo(done);
    }

    @Test
    void aSidecarFailureFromTheWriterIsSettledAfterARestart() throws Exception {
        PartWriterTest.FaultyStorage faulty = new PartWriterTest.FaultyStorage(storage, Long.MAX_VALUE, true);
        ClosedPart closed;
        try (PartWriter writer = new PartWriter(faulty, layout, PartWriterTest.OBJECT, 1, PartWriterTest.BIG)) {
            writer.append(PartWriterTest.line(1), RecordIdentity.ofPg(1L));
            closed = writer.finish();
            assertThatThrownBy(writer::publish).isInstanceOf(IOException.class);
        }
        ClosedPart saved = fromRecord(closed);
        PartInfo info = PartSettler.settle(new LocalArchiveStorage(root), layout, saved);
        assertThat(info.records()).isEqualTo(closed.records());
        assertThat(storage.list("")).containsExactlyInAnyOrder(closed.dataKey(), closed.sidecarKey());
        ArchiveCheck.sidecarMatchesData(file(closed.dataKey()), file(closed.sidecarKey()));
    }

    @Test
    void aFileThatWasJustPublishedButHasAnotherSizeOnDiskIsRefused() throws Exception {
        ClosedPart closed = finished(storage);
        HeadSizeStorage wrong = new HeadSizeStorage(storage, ".ids.jsonl.zst", 1);
        assertThatThrownBy(() -> PartSettler.settle(wrong, layout, closed)).isInstanceOf(PartSettlementException.class)
                .hasMessageContaining("size");
    }

    @Test
    void aClosedPartWithAMissingValueIsAClearRefusal() {
        ClosedPart ok = fromRecord(new ClosedPart(1, "a", "b", "c", "d", 1, "e", 1, "f", 1, 1, RecordIdentity.ofPg(1L),
                RecordIdentity.ofPg(1L)));
        assertThat(ok.records()).isEqualTo(1);
        assertThatThrownBy(() -> new ClosedPart(1, "a", "b", "c", "d", 1, "e", 1, "f", 1, 1, null, RecordIdentity.ofPg(1L)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("firstId");
        assertThatThrownBy(() -> new ClosedPart(1, null, "b", "c", "d", 1, "e", 1, "f", 1, 1, RecordIdentity.ofPg(1L),
                RecordIdentity.ofPg(1L))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("dataKey");
        assertThatThrownBy(() -> PartSettler.settle(storage, layout, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void discardUnpublishedRemovesOnlyTempsAndNeverAPublishedFile() throws Exception {
        ClosedPart closed = finished(storage);
        storage.publish(storage.reopenTemp(closed.dataTempKey(), closed.dataKey()));
        PartSettler.discardUnpublished(storage, closed);
        PartSettler.discardUnpublished(storage, closed);
        assertThat(storage.list("")).containsExactly(closed.dataKey());
        assertThat(Files.exists(file(closed.sidecarTempKey()))).isFalse();
    }
}
