package com.lifetrenz.darp.archivewriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lifetrenz.darp.archiveformat.RecordIdentity;
import com.lifetrenz.darp.storage.ArchiveText;
import com.lifetrenz.darp.storage.LocalArchiveStorage;
import com.lifetrenz.darp.storage.ObjectFolderName;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A whole archive written to disk through {@link LocalArchiveStorage} and checked three ways: the Java ArchiveCheck,
 * the real {@code sha256sum -c} (Git for Windows) and the real {@code zstd -t} (host, or a local container).
 */
class ArchiveEndToEndTest {

    @TempDir
    Path root;
    LocalArchiveStorage storage;
    ArchiveLayout layout;
    Path execDir;
    List<ManifestData.ObjectEntry> objects;
    ManifestFiles files;
    ManifestData data;

    @BeforeEach
    void write() throws Exception {
        storage = new LocalArchiveStorage(root);
        layout = ArchiveLayout.of("local", 1, 11, null, 3, 1);
        PartLimits limits = new PartLimits(40, 1L << 30, 6);
        PartSetWriter main = PartSetWriters.open(storage, layout, "activity_audit", limits);
        for (int i = 1; i <= 100; i++) {
            main.append("{\"id\":" + i + ",\"name\":\"record-" + i + " مرحبا €😀\",\"n\":null}", RecordIdentity.ofPg((long) i));
        }
        PartSetWriter child = PartSetWriters.open(storage, layout, ObjectFolderName.of("activity_audit_change"), limits);
        for (int i = 1; i <= 10; i++) {
            child.append("{\"id\":" + i + ",\"audit_id\":" + (i * 5) + "}", RecordIdentity.ofPg((long) i));
        }
        PartSetWriter empty = PartSetWriters.open(storage, layout, "api_audit_log", limits);
        objects = new ArrayList<>(List.of(
                new ManifestData.ObjectEntry("activity_audit", "MAIN", null, null, main.finish()),
                new ManifestData.ObjectEntry("activity_audit_change", "CHILD", "activity_audit", "audit_id", child.finish()),
                new ManifestData.ObjectEntry("api_audit_log", "CHILD", "activity_audit", "audit_id", empty.finish())));
        data = new ManifestData("000001", Instant.parse("2026-12-12T02:00:05Z"), "local",
                new ManifestData.Scope(new ManifestData.Party(1, "Customer One"), new ManifestData.Party(11, "Business 11"),
                        ManifestData.Site.allIncludingUnassigned(), List.of()),
                new ManifestData.Source("ipd-service", "POSTGRESQL", "ipd", "public.activity_audit", "id",
                        "sha256:" + "c".repeat(64)),
                new ManifestData.Config("cfg-1", 1, "activity_timestamp", null, Instant.parse("2026-11-12T00:00:00Z"),
                        "UTC", "{\"all\":[]}"),
                objects, new ManifestData.Counts(100, 100, 0), new ManifestData.Tool("darp", "1.0.0"));
        files = ArchiveFiles.publishManifestAndChecksums(storage, layout, data);
        execDir = root.resolve(layout.prefix().replace('/', java.io.File.separatorChar));
    }

    @Test
    void theLayoutOnDiskIsTheDocumentedOne() throws Exception {
        List<String> keys = storage.list("");
        assertThat(keys).contains(layout.manifestKey(), layout.checksumsKey(),
                layout.dataPartKey("activity_audit", 1), layout.dataPartKey("activity_audit", 3),
                layout.sidecarKey("activity_audit", 3), layout.dataPartKey(ObjectFolderName.of("activity_audit_change"), 1));
        assertThat(keys).allMatch(k -> k.startsWith("env=local/cust=1/biz=11/site=ALL/obj=3/exec=000001/"));
        assertThat(keys).noneMatch(k -> k.contains("api_audit_log")).as("an empty object writes no part");
        assertThat(files.manifest().key()).isEqualTo(layout.manifestKey());
        assertThat(files.checksums().key()).isEqualTo(layout.checksumsKey());
    }

    @Test
    void javaArchiveCheckPassesEverything() throws Exception {
        List<String> zst = ArchiveCheck.zstdFiles(execDir);
        List<String> sums = ArchiveCheck.checksums(execDir);
        System.out.println("T09-ARCHIVECHECK zstd:\n  " + String.join("\n  ", zst));
        System.out.println("T09-ARCHIVECHECK checksums:\n  " + String.join("\n  ", sums));
        assertThat(zst).hasSize(8); // 3 + 1 data parts, each with a sidecar
        assertThat(sums).hasSize(9); // the 8 above and manifest.json
        for (PartInfo part : allParts()) {
            ArchiveCheck.sidecarMatchesData(execDir.resolve(part.dataRelativeKey()),
                    execDir.resolve(part.sidecarRelativeKey()));
        }
    }

    @Test
    void realSha256sumAcceptsTheArchive() throws Exception {
        ExternalTools.Result result = ExternalTools.sha256sumCheck(execDir, "checksums.sha256");
        System.out.println("T09-SHA256SUM (" + result.how() + ") exit " + result.exitCode() + ":\n" + result.output());
        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).contains("manifest.json: OK");
        assertThat(result.output().lines().filter(l -> l.endsWith(": OK")).count()).isEqualTo(9);
        assertThat(result.output()).doesNotContain("FAILED");
    }

    @Test
    void realZstdTestAcceptsEveryPartAndSidecar() throws Exception {
        int tested = 0;
        for (PartInfo part : allParts()) {
            for (String relative : List.of(part.dataRelativeKey(), part.sidecarRelativeKey())) {
                ExternalTools.Result result = ExternalTools.zstdTest(execDir.resolve(relative));
                System.out.println("T09-ZSTD-T (" + result.how() + ") " + relative + " exit " + result.exitCode() + ": "
                        + result.output().strip());
                assertThat(result.exitCode()).as(relative + " " + result.output()).isZero();
                tested++;
            }
        }
        assertThat(tested).isEqualTo(8);
    }

    @Test
    void theRealToolsAndArchiveCheckBothRejectAFlippedByte() throws Exception {
        PartInfo part = objects.get(0).parts().get(1);
        Path data = execDir.resolve(part.dataRelativeKey());
        byte[] bytes = Files.readAllBytes(data);
        bytes[bytes.length / 2] ^= 0x01;
        Files.write(data, bytes);
        ExternalTools.Result sum = ExternalTools.sha256sumCheck(execDir, "checksums.sha256");
        assertThat(sum.exitCode()).isNotZero();
        assertThat(sum.output()).contains("part-000002.jsonl.zst: FAILED");
        assertThatThrownBy(() -> ArchiveCheck.checksums(execDir)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("part-000002.jsonl.zst");
        ExternalTools.Result zstd = ExternalTools.zstdTest(data);
        assertThat(zstd.exitCode()).isNotZero();
        assertThatThrownBy(() -> ArchiveCheck.decompressSingleFrameWithChecksum(data)).isInstanceOf(Throwable.class);
    }

    @Test
    void noOutputFileContainsACarriageReturn() throws Exception {
        for (String key : storage.list("")) {
            byte[] raw = Files.readAllBytes(root.resolve(key.replace('/', java.io.File.separatorChar)));
            byte[] text = key.endsWith(".zst")
                    ? ArchiveCheck.decompressSingleFrameWithChecksum(root.resolve(key.replace('/', java.io.File.separatorChar)))
                    : raw;
            assertThat(ArchiveText.violations(text)).as(key).isEmpty();
            assertThat(text).as(key).doesNotContain((byte) '\r');
        }
    }

    @Test
    void theChecksumsFileListsTheManifestShaAsPublished() throws Exception {
        String text = Files.readString(execDir.resolve("checksums.sha256"));
        assertThat(text).contains(files.manifest().sha256() + "  manifest.json\n");
        assertThat(text).doesNotContain("checksums.sha256").doesNotContain("_FINALIZED");
        assertThat(files.manifest().sha256()).isEqualTo(ArchiveCheck.sha256(Files.readAllBytes(execDir.resolve("manifest.json"))));
    }

    @Test
    void publishingADifferentManifestIsRefusedAndTheSameOneAgainChangesNothing() throws Exception {
        byte[] before = Files.readAllBytes(execDir.resolve("manifest.json"));
        ManifestData again = new ManifestData("000001", Instant.parse("2026-12-13T02:00:05Z"), "local",
                new ManifestData.Scope(new ManifestData.Party(1, "x"), new ManifestData.Party(11, "y"),
                        ManifestData.Site.allIncludingUnassigned(), List.of()),
                new ManifestData.Source("s", "POSTGRESQL", "d", "public.t", "id", "sha256:f"),
                new ManifestData.Config("c", 1, "f", null, Instant.parse("2026-11-12T00:00:00Z"), "UTC", "{}"),
                objects, new ManifestData.Counts(1, 1, 0), new ManifestData.Tool("darp", "1"));
        // a different manifest never replaces the published one: the published file is not the recorded one, so it is refused
        assertThatThrownBy(() -> ArchiveFiles.publishManifestAndChecksums(storage, layout, again))
                .isInstanceOf(ManifestSettlementException.class);
        assertThat(Files.readAllBytes(execDir.resolve("manifest.json"))).isEqualTo(before);
        // the same data again changes nothing and gives the same two files
        assertThat(ArchiveFiles.publishManifestAndChecksums(storage, layout, data)).isEqualTo(files);
        assertThat(Files.readAllBytes(execDir.resolve("manifest.json"))).isEqualTo(before);

    }

    @Test
    void theManifestListsTheSamePartsAsTheDisk() throws Exception {
        var manifest = new com.fasterxml.jackson.databind.ObjectMapper().readTree(execDir.resolve("manifest.json").toFile());
        List<String> listed = new ArrayList<>();
        for (var object : manifest.get("objects")) {
            for (var part : object.get("parts")) {
                listed.add(part.get("key").asText());
                listed.add(part.at("/sidecar/key").asText());
                assertThat(Files.size(execDir.resolve(part.get("key").asText()))).isEqualTo(part.get("bytes").asLong());
            }
        }
        List<String> onDisk = new ArrayList<>(storage.list("").stream().map(layout::relative)
                .filter(k -> k.startsWith("data/")).toList());
        assertThat(listed).containsExactlyInAnyOrderElementsOf(onDisk);
        assertThat(manifest.at("/objects/0/recordCount").asLong()).isEqualTo(100);
    }

    private List<PartInfo> allParts() {
        List<PartInfo> all = new ArrayList<>();
        objects.forEach(o -> all.addAll(o.parts()));
        return all;
    }

    @Test
    void helperIsNotLeavingTempFilesBehind() throws IOException {
        try (var walk = Files.walk(root)) {
            assertThat(walk.filter(p -> p.getFileName().toString().endsWith(".darp-tmp"))).isEmpty();
        }
    }
}
