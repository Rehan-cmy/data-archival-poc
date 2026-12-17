package com.lifetrenz.darp.archivewriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lifetrenz.darp.storage.LocalArchiveStorage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * manifest.json then checksums.sha256: the sizes and SHA-256 are recorded first (prepare), then settle publishes only what
 * is missing, never rebuilds a published manifest and never overwrites. Every crash point is covered.
 */
class ManifestSettleTest {

    @TempDir
    Path root;
    LocalArchiveStorage storage;
    ArchiveLayout layout;
    ManifestData data;

    @BeforeEach
    void setUp() throws IOException {
        storage = new LocalArchiveStorage(root);
        layout = ArchiveLayout.of("local", 1, 11, null, 3, 1);
        data = ManifestBuilderTest.data(List.of(ManifestBuilderTest.main(List.of(ManifestBuilderTest.part(1, 30),
                ManifestBuilderTest.part(2, 11)))));
    }

    Path file(String key) {
        return root.resolve(key.replace('/', java.io.File.separatorChar));
    }

    static ManifestData withCreatedAt(ManifestData d, Instant createdAt) {
        return new ManifestData(d.executionId(), createdAt, d.environmentCode(), d.scope(), d.source(), d.config(),
                d.objects(), d.counts(), d.tool());
    }

    @Test
    void prepareRecordsTheSizeAndSha256OfBothFilesBeforeAnythingIsPublished() throws Exception {
        ArchiveFiles.Prepared prepared = ArchiveFiles.prepare(layout, data);
        ArchiveFiles.Record record = prepared.record();
        assertThat(record.manifestBytes()).isEqualTo(prepared.manifest().length);
        assertThat(record.manifestSha256()).isEqualTo(ArchiveCheck.sha256(prepared.manifest()));
        assertThat(record.checksumsBytes()).isEqualTo(prepared.checksums().length);
        assertThat(record.checksumsSha256()).isEqualTo(ArchiveCheck.sha256(prepared.checksums()));
        assertThat(new String(prepared.checksums(), StandardCharsets.UTF_8)).contains(record.manifestSha256() + "  manifest.json");
        assertThat(storage.list("")).isEmpty();
        assertThat(ArchiveFiles.prepare(layout, data).record()).isEqualTo(record);
    }

    @Test
    void nothingPublishedBothFilesArePublishedInOrder() throws Exception {
        ArchiveFiles.Record record = ArchiveFiles.prepare(layout, data).record();
        ManifestFiles files = ArchiveFiles.settle(storage, layout, data, record);
        assertThat(files.manifest().sha256()).isEqualTo(record.manifestSha256());
        assertThat(files.checksums().sha256()).isEqualTo(record.checksumsSha256());
        assertThat(storage.list("")).containsExactlyInAnyOrder(layout.manifestKey(), layout.checksumsKey());
    }

    @Test
    void crashAfterTheManifestOnlyTheChecksumsArePublishedAndTheManifestIsNotTouched() throws Exception {
        ArchiveFiles.Prepared prepared = ArchiveFiles.prepare(layout, data);
        storage.publish(layout.manifestKey(), prepared.manifest());
        byte[] manifestBefore = Files.readAllBytes(file(layout.manifestKey()));
        ManifestFiles files = ArchiveFiles.settle(storage, layout, data, prepared.record());
        assertThat(Files.readAllBytes(file(layout.manifestKey()))).isEqualTo(manifestBefore);
        assertThat(files.checksums().sha256()).isEqualTo(prepared.record().checksumsSha256());
        assertThat(storage.list("")).containsExactlyInAnyOrder(layout.manifestKey(), layout.checksumsKey());
    }

    @Test
    void aLaterRunWithANewCreatedAtNeverRebuildsThePublishedManifest() throws Exception {
        ArchiveFiles.Prepared prepared = ArchiveFiles.prepare(layout, data);
        storage.publish(layout.manifestKey(), prepared.manifest());
        ManifestData later = withCreatedAt(data, Instant.parse("2030-01-01T00:00:00Z"));
        ArchiveFiles.settle(storage, layout, later, prepared.record());
        assertThat(ManifestBuilderTest.parse(Files.readAllBytes(file(layout.manifestKey()))).get("createdAt").asText())
                .isEqualTo("2026-12-12T02:00:05Z");
        assertThat(storage.head(layout.manifestKey()).orElseThrow().sha256()).isEqualTo(prepared.record().manifestSha256());
    }

    @Test
    void bothPublishedNothingChangesAndItCanRunManyTimes() throws Exception {
        ArchiveFiles.Record record = ArchiveFiles.prepare(layout, data).record();
        ManifestFiles first = ArchiveFiles.settle(storage, layout, data, record);
        byte[] manifest = Files.readAllBytes(file(layout.manifestKey()));
        byte[] checksums = Files.readAllBytes(file(layout.checksumsKey()));
        for (int i = 0; i < 3; i++) {
            assertThat(ArchiveFiles.settle(storage, layout, data, record)).isEqualTo(first);
        }
        assertThat(Files.readAllBytes(file(layout.manifestKey()))).isEqualTo(manifest);
        assertThat(Files.readAllBytes(file(layout.checksumsKey()))).isEqualTo(checksums);
    }

    @Test
    void afterARestartTheSavedRecordAndTheSameDataAreEnough() throws Exception {
        ArchiveFiles.Prepared prepared = ArchiveFiles.prepare(layout, data);
        storage.publish(layout.manifestKey(), prepared.manifest());
        ArchiveFiles.Record saved = new ArchiveFiles.Record(prepared.record().manifestBytes(),
                prepared.record().manifestSha256(), prepared.record().checksumsBytes(), prepared.record().checksumsSha256());
        ManifestFiles done = ArchiveFiles.settle(new LocalArchiveStorage(root), layout, data, saved);
        assertThat(ArchiveFiles.settle(new LocalArchiveStorage(root), layout, data, saved)).isEqualTo(done);
    }

    @Test
    void aPublishedManifestThatIsNotTheRecordedOneIsRefusedAndNothingElseIsPublished() throws Exception {
        ArchiveFiles.Record record = ArchiveFiles.prepare(layout, data).record();
        storage.publish(layout.manifestKey(), "{}\n".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> ArchiveFiles.settle(storage, layout, data, record))
                .isInstanceOf(ManifestSettlementException.class).hasMessageContaining("manifest.json");
        assertThat(storage.list("")).containsExactly(layout.manifestKey());
    }

    @Test
    void aMissingManifestThatCannotBeRebuiltIdenticallyIsRefusedAndNothingIsPublished() throws Exception {
        ArchiveFiles.Record record = ArchiveFiles.prepare(layout, data).record();
        ManifestData changed = withCreatedAt(data, Instant.parse("2030-01-01T00:00:00Z"));
        assertThatThrownBy(() -> ArchiveFiles.settle(storage, layout, changed, record))
                .isInstanceOf(ManifestSettlementException.class);
        assertThat(storage.list("")).isEmpty();
    }

    @Test
    void aWrongRecordedChecksumsHashOrSizeIsRefusedBeforeAnythingIsPublished() throws Exception {
        ArchiveFiles.Record good = ArchiveFiles.prepare(layout, data).record();
        ArchiveFiles.Record[] bad = {
                new ArchiveFiles.Record(good.manifestBytes(), good.manifestSha256(), good.checksumsBytes(), "0".repeat(64)),
                new ArchiveFiles.Record(good.manifestBytes(), good.manifestSha256(), good.checksumsBytes() + 1,
                        good.checksumsSha256()),
                new ArchiveFiles.Record(good.manifestBytes() + 1, good.manifestSha256(), good.checksumsBytes(),
                        good.checksumsSha256()),
                new ArchiveFiles.Record(good.manifestBytes(), "1".repeat(64), good.checksumsBytes(), good.checksumsSha256())};
        for (ArchiveFiles.Record record : bad) {
            assertThatThrownBy(() -> ArchiveFiles.settle(storage, layout, data, record))
                    .isInstanceOf(ManifestSettlementException.class);
            assertThat(storage.list("")).isEmpty();
        }
    }

    @Test
    void aPublishedChecksumsFileThatIsNotTheRecordedOneIsRefused() throws Exception {
        ArchiveFiles.Prepared prepared = ArchiveFiles.prepare(layout, data);
        storage.publish(layout.manifestKey(), prepared.manifest());
        storage.publish(layout.checksumsKey(), "x\n".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> ArchiveFiles.settle(storage, layout, data, prepared.record()))
                .isInstanceOf(ManifestSettlementException.class).hasMessageContaining("checksums.sha256");
    }

    @Test
    void theOldOneStepCallStillWorksAndIsTheSameAsPrepareThenSettle() throws Exception {
        ManifestFiles files = ArchiveFiles.publishManifestAndChecksums(storage, layout, data);
        assertThat(files.manifest().sha256()).isEqualTo(ArchiveFiles.prepare(layout, data).record().manifestSha256());
    }

    // ---- the manifest belongs to the execution folder ------------------------------------------------------------------

    @Test
    void theExecutionIdOfTheManifestMustBeTheExecFolder() {
        ArchiveLayout other = ArchiveLayout.of("local", 1, 11, null, 3, 2);
        assertThatThrownBy(() -> ArchiveFiles.prepare(other, data)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("execution");
        assertThat(layout.executionFolderId()).isEqualTo("000001");
        assertThat(ArchiveLayout.of("local", 1, 11, null, 3, 1234567).executionFolderId()).isEqualTo("1234567");
        ManifestData numeric = new ManifestData("1", data.createdAt(), data.environmentCode(), data.scope(), data.source(),
                data.config(), data.objects(), data.counts(), data.tool());
        assertThatThrownBy(() -> ArchiveFiles.prepare(layout, numeric)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void thePartsOfTheManifestMustLieInTheExecutionFolder() {
        ArchiveLayout other = ArchiveLayout.of("local", 1, 11, null, 4, 1);
        assertThatThrownBy(() -> ArchiveFiles.prepare(other, data)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("execution");
    }

    // ---- the published size is checked with head() ---------------------------------------------------------------------

    @Test
    void aPublishedManifestWhoseSizeHeadReportsDifferentlyFailsTheSettle() throws Exception {
        ArchiveFiles.Record record = ArchiveFiles.prepare(layout, data).record();
        HeadSizeStorage wrong = new HeadSizeStorage(storage, "manifest.json", 1);
        assertThatThrownBy(() -> ArchiveFiles.settle(wrong, layout, data, record))
                .isInstanceOf(ManifestSettlementException.class).hasMessageContaining("size");
    }
}
