package com.lifetrenz.darp.archivewriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lifetrenz.darp.archiveformat.RecordIdentity;
import com.lifetrenz.darp.storage.LocalArchiveStorage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A restarted run continues after the parts that are already published: part number, record count and last id. */
class PartSetWriterResumeTest {

    @TempDir
    Path root;
    LocalArchiveStorage storage;
    ArchiveLayout layout;
    final PartLimits two = new PartLimits(2, 1L << 40, 6);

    @BeforeEach
    void setUp() throws IOException {
        storage = new LocalArchiveStorage(root);
        layout = ArchiveLayout.of("local", 1, 11, null, 3, 1);
    }

    static RecordIdentity id(long i) {
        return RecordIdentity.ofPg(i);
    }

    PartSetWriter resumed(PartSetWriter.Resume resume) {
        return new PartSetWriter(storage, layout, "t", two, closed -> { }, resume);
    }

    @Test
    void theDefaultStartsAtPartOneWithNothingBefore() throws Exception {
        PartSetWriter set = PartSetWriters.open(storage, layout, "t", two);
        set.append(PartWriterTest.line(1), id(1));
        assertThat(set.recordsWritten()).isEqualTo(1);
        assertThat(set.finish().get(0).partNo()).isEqualTo(1);
        assertThat(PartSetWriter.Resume.fromStart()).isEqualTo(new PartSetWriter.Resume(1, 0, null));
    }

    @Test
    void aResumedRunContinuesWithTheNextPartNumberAndCountsFromTheRecordsBefore() throws Exception {
        PartSetWriter first = PartSetWriters.open(storage, layout, "t", two);
        for (int i = 1; i <= 4; i++) {
            first.append(PartWriterTest.line(i), id(i));
        }
        List<PartInfo> before = first.finish();
        assertThat(before).extracting(PartInfo::partNo).containsExactly(1, 2);

        // the process restarts: the saved facts are the next part number, 4 records and the last published id
        PartSetWriter set = resumed(new PartSetWriter.Resume(3, 4, before.get(1).lastId()));
        assertThat(set.recordsWritten()).isEqualTo(4);
        for (int i = 5; i <= 7; i++) {
            set.append(PartWriterTest.line(i), id(i));
        }
        assertThat(set.recordsWritten()).isEqualTo(7);
        List<PartInfo> after = set.finish();
        assertThat(after).extracting(PartInfo::partNo).containsExactly(3, 4);
        assertThat(after.get(0).dataKey()).isEqualTo(layout.dataPartKey("t", 3));
        assertThat(after.get(0).firstId()).isEqualTo(id(5));
        assertThat(after.get(1).lastId()).isEqualTo(id(7));
        List<PartInfo> all = new ArrayList<>(before);
        all.addAll(after);
        ManifestData data = ManifestBuilderTest.data(List.of(new ManifestData.ObjectEntry("t", "MAIN", null, null, all)));
        assertThat(ManifestBuilder.build(data)).isNotEmpty();
    }

    @Test
    void theFirstIdAfterAResumeMustBeHigherThanTheLastPublishedId() throws Exception {
        for (long bad : new long[] {4, 3, 1}) {
            PartSetWriter set = resumed(new PartSetWriter.Resume(3, 4, id(4)));
            assertThatThrownBy(() -> set.append(PartWriterTest.line(9), id(bad))).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("increas");
            assertThat(set.isFailed()).isTrue();
        }
        PartSetWriter ok = resumed(new PartSetWriter.Resume(3, 4, id(4)));
        ok.append(PartWriterTest.line(5), id(5));
        assertThat(ok.finish()).hasSize(1);
    }

    @Test
    void theOrderRuleAfterAResumeAlsoHoldsForTextAndOtherTypes() throws Exception {
        PartSetWriter text = resumed(new PartSetWriter.Resume(2, 2, RecordIdentity.ofPg("b")));
        assertThatThrownBy(() -> text.append(PartWriterTest.line(1), RecordIdentity.ofPg("a")))
                .isInstanceOf(IllegalArgumentException.class);
        PartSetWriter same = resumed(new PartSetWriter.Resume(2, 2, RecordIdentity.ofPg("b")));
        assertThatThrownBy(() -> same.append(PartWriterTest.line(1), RecordIdentity.ofPg("b")))
                .isInstanceOf(IllegalArgumentException.class);
        PartSetWriter mixed = resumed(new PartSetWriter.Resume(2, 2, RecordIdentity.ofPg("b")));
        assertThatThrownBy(() -> mixed.append(PartWriterTest.line(1), id(99))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("type");
        PartSetWriter ok = resumed(new PartSetWriter.Resume(2, 2, RecordIdentity.ofPg("b")));
        ok.append(PartWriterTest.line(1), RecordIdentity.ofPg("c"));
        assertThat(ok.finish().get(0).partNo()).isEqualTo(2);
    }

    @Test
    void aResumeThatDoesNotMakeSenseIsRefused() {
        assertThatThrownBy(() -> new PartSetWriter.Resume(0, 0, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PartSetWriter.Resume(1, -1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PartSetWriter.Resume(1, 0, id(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PartSetWriter.Resume(3, 4, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PartSetWriter.Resume(3, 0, id(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PartSetWriter.Resume(2, 0, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PartSetWriter(storage, layout, "t", two, closed -> { }, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aResumedRunThatFindsThePartAlreadyPublishedRefusesToOverwriteIt() throws Exception {
        PartSetWriter first = PartSetWriters.open(storage, layout, "t", two);
        first.append(PartWriterTest.line(1), id(1));
        first.finish();
        PartSetWriter again = resumed(new PartSetWriter.Resume(1, 0, null));
        assertThatThrownBy(() -> again.append(PartWriterTest.line(1), id(1))).isInstanceOf(com.lifetrenz.darp.storage.ArchiveKeyExistsException.class);
    }
}
