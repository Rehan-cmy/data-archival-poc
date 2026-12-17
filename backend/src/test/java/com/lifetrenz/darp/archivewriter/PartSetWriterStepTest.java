package com.lifetrenz.darp.archivewriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lifetrenz.darp.archiveformat.RecordIdentity;
import com.lifetrenz.darp.storage.LocalArchiveStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The step T10 must supply between finish and publish: it records PUBLISHING. If it fails, nothing is published. */
class PartSetWriterStepTest {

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

    Path file(String key) {
        return root.resolve(key.replace('/', java.io.File.separatorChar));
    }

    @Test
    void theStepIsRequired() {
        assertThatThrownBy(() -> new PartSetWriter(storage, layout, "t", two, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void theStepRunsForEveryPartBeforeAnyFinalKeyExistsAndGetsTheTempKeysAndTheExpectedHashes() throws Exception {
        List<ClosedPart> seen = new ArrayList<>();
        List<Boolean> visibleDuringStep = new ArrayList<>();
        PartSetWriter set = new PartSetWriter(storage, layout, "t", two, closed -> {
            seen.add(closed);
            visibleDuringStep.add(storage.exists(closed.dataKey()) || storage.exists(closed.sidecarKey()));
            assertThat(Files.isRegularFile(file(closed.dataTempKey()))).isTrue();
            assertThat(Files.isRegularFile(file(closed.sidecarTempKey()))).isTrue();
        });
        for (int i = 1; i <= 5; i++) {
            set.append(PartWriterTest.line(i), RecordIdentity.ofPg((long) i));
        }
        List<PartInfo> parts = set.finish();
        assertThat(seen).extracting(ClosedPart::partNo).containsExactly(1, 2, 3);
        assertThat(visibleDuringStep).containsExactly(false, false, false);
        for (int i = 0; i < 3; i++) {
            assertThat(parts.get(i).dataSha256()).isEqualTo(seen.get(i).dataSha256());
            assertThat(parts.get(i).sidecarSha256()).isEqualTo(seen.get(i).sidecarSha256());
            assertThat(parts.get(i).dataKey()).isEqualTo(seen.get(i).dataKey());
        }
        assertThat(set.unsettled()).isNull();
    }

    @Test
    void ifTheStepFailsWhileRollingThePartIsNotPublishedTheSetFailsAndTheTempsAreKept() throws Exception {
        List<ClosedPart> seen = new ArrayList<>();
        PartSetWriter set = new PartSetWriter(storage, layout, "t", two, closed -> {
            seen.add(closed);
            if (closed.partNo() == 2) {
                throw new IOException("the database is down");
            }
        });
        for (int i = 1; i <= 4; i++) {
            set.append(PartWriterTest.line(i), RecordIdentity.ofPg((long) i));
        }
        // record 5 rolls part 2 and the step fails for it
        assertThatThrownBy(() -> set.append(PartWriterTest.line(5), RecordIdentity.ofPg(5L))).isInstanceOf(IOException.class)
                .hasMessageContaining("database");
        assertThat(set.isFailed()).isTrue();
        assertThat(set.published()).extracting(PartInfo::partNo).containsExactly(1);
        assertThat(storage.list("")).containsExactlyInAnyOrder(layout.dataPartKey("t", 1), layout.sidecarKey("t", 1));
        ClosedPart pending = set.unsettled();
        assertThat(pending).isNotNull();
        assertThat(pending.partNo()).isEqualTo(2);
        assertThat(Files.isRegularFile(file(pending.dataTempKey()))).isTrue();
        assertThat(Files.isRegularFile(file(pending.sidecarTempKey()))).isTrue();
        assertThatThrownBy(() -> set.append(PartWriterTest.line(6), RecordIdentity.ofPg(6L)))
                .isInstanceOf(IllegalStateException.class);
        // the caller can still finish what was only prepared
        PartSettler.settle(storage, layout, pending);
        assertThat(storage.list("")).hasSize(4);
    }

    @Test
    void ifTheStepFailsForTheLastPartFinishFailsAndNothingIsPublishedForIt() throws Exception {
        PartSetWriter set = new PartSetWriter(storage, layout, "t", two, closed -> {
            throw new IllegalStateException("could not save PUBLISHING");
        });
        set.append(PartWriterTest.line(1), RecordIdentity.ofPg(1L));
        assertThatThrownBy(set::finish).isInstanceOf(IllegalStateException.class).hasMessageContaining("PUBLISHING");
        assertThat(set.isFailed()).isTrue();
        assertThat(storage.list("")).isEmpty();
        assertThat(set.unsettled()).isNotNull();
        assertThat(set.published()).isEmpty();
    }

    @Test
    void aFailedPublishAfterTheStepLeavesThePartUnsettledForTheCaller() throws Exception {
        PartWriterTest.FaultyStorage faulty = new PartWriterTest.FaultyStorage(storage, Long.MAX_VALUE, true);
        PartSetWriter set = new PartSetWriter(faulty, layout, "t", two, closed -> { });
        set.append(PartWriterTest.line(1), RecordIdentity.ofPg(1L));
        assertThatThrownBy(set::finish).isInstanceOf(IOException.class);
        ClosedPart pending = set.unsettled();
        assertThat(pending).isNotNull();
        assertThat(storage.list("")).containsExactly(pending.dataKey());
        PartSettler.settle(new LocalArchiveStorage(root), layout, pending);
        assertThat(storage.list("")).containsExactlyInAnyOrder(pending.dataKey(), pending.sidecarKey());
    }
}
