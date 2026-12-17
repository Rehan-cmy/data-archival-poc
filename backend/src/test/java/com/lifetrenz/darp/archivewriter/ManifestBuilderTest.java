package com.lifetrenz.darp.archivewriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lifetrenz.darp.archiveformat.RecordIdentity;
import com.lifetrenz.darp.storage.ArchiveText;
import com.lifetrenz.darp.storage.ObjectFolderName;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The manifest (TDD 7.6): exactly the documented shape, written once, LF only, and never any record content. */
class ManifestBuilderTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    static final String SHA_A = "a".repeat(64);
    static final String SHA_B = "b".repeat(64);

    static PartInfo part(int no, long records) {
        return part("activity_audit", no, records);
    }

    static PartInfo part(String folder, int no, long records) {
        String suffix = String.format("%06d", no);
        return new PartInfo(no, "env=local/cust=1/biz=11/site=ALL/obj=3/exec=000001/data/" + folder + "/part-" + suffix
                + ".jsonl.zst", "data/" + folder + "/part-" + suffix + ".jsonl.zst", 1000 + no, SHA_A,
                "env=local/cust=1/biz=11/site=ALL/obj=3/exec=000001/data/" + folder + "/part-" + suffix
                        + ".ids.jsonl.zst", "data/" + folder + "/part-" + suffix + ".ids.jsonl.zst", 200 + no, SHA_B,
                records, records * 50, RecordIdentity.ofPg(100L * no + 1), RecordIdentity.ofPg(100L * no + records));
    }

    static ManifestData.ObjectEntry main(List<PartInfo> parts) {
        return new ManifestData.ObjectEntry("activity_audit", "MAIN", null, null, parts);
    }

    static ManifestData data(List<ManifestData.ObjectEntry> objects) {
        return new ManifestData("000001", Instant.parse("2026-12-12T02:00:05.987Z"), "local",
                new ManifestData.Scope(new ManifestData.Party(1, "Customer One"), new ManifestData.Party(11, "Business 11"),
                        ManifestData.Site.allIncludingUnassigned(), List.of(12L)),
                new ManifestData.Source("ipd-service", "POSTGRESQL", "ipd", "public.activity_audit", "id",
                        "sha256:" + "c".repeat(64)),
                new ManifestData.Config("cfg-1", 3, "activity_timestamp", Instant.parse("2026-10-01T00:00:00Z"),
                        Instant.parse("2026-11-12T00:00:00Z"), "UTC", "{\"all\":[]}"),
                objects, new ManifestData.Counts(41230, 41230, 312), new ManifestData.Tool("darp", "1.0.0"));
    }

    static List<String> names(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    static JsonNode parse(byte[] manifest) throws Exception {
        return JSON.readTree(manifest);
    }

    @Test
    void theManifestHasTheTddShapeInTheTddOrder() throws Exception {
        List<ManifestData.ObjectEntry> objects = List.of(main(List.of(part(1, 30), part(2, 11))),
                new ManifestData.ObjectEntry("activity_audit_change", "CHILD", "activity_audit", "audit_id",
                        List.of(part(ObjectFolderName.of("activity_audit_change"), 1, 5))));
        JsonNode m = parse(ManifestBuilder.build(data(objects)));
        List<String> top = new ArrayList<>();
        m.fieldNames().forEachRemaining(top::add);
        assertThat(top).containsExactly("formatVersion", "executionId", "createdAt", "environment", "scope", "source",
                "config", "serialization", "objects", "counts", "tool");
        assertThat(m.get("formatVersion").asInt()).isEqualTo(1);
        assertThat(m.get("executionId").asText()).isEqualTo("000001");
        assertThat(m.get("createdAt").asText()).isEqualTo("2026-12-12T02:00:05Z");
        assertThat(m.at("/environment/code").asText()).isEqualTo("local");
        assertThat(m.at("/scope/customer/coreId").asLong()).isEqualTo(1);
        assertThat(m.at("/scope/business/name").asText()).isEqualTo("Business 11");
        assertThat(m.at("/scope/site/mode").asText()).isEqualTo("ALL_INCLUDING_UNASSIGNED");
        assertThat(m.at("/scope/regionIds/0").asLong()).isEqualTo(12);
        assertThat(m.at("/source/object").asText()).isEqualTo("public.activity_audit");
        assertThat(m.at("/source/schemaFingerprint").asText()).startsWith("sha256:");
        assertThat(m.at("/config/windowLower").asText()).isEqualTo("2026-10-01T00:00:00Z");
        assertThat(m.at("/config/cutoffTimeZone").asText()).isEqualTo("UTC");
        assertThat(m.at("/config/conditions/all").isArray()).isTrue();
        assertThat(m.at("/serialization/format").asText()).isEqualTo("JSONL");
        assertThat(m.at("/serialization/compression").asText()).isEqualTo("zstd");
        assertThat(m.at("/serialization/typeConvention").asText()).isEqualTo("darp-pg-v1");
        assertThat(m.at("/serialization/hash").asText()).isEqualTo("SHA-256/canonical-v1");
        assertThat(m.at("/objects/0/name").asText()).isEqualTo("activity_audit");
        assertThat(m.at("/objects/0/role").asText()).isEqualTo("MAIN");
        assertThat(m.at("/objects/0/recordCount").asLong()).isEqualTo(41);
        JsonNode p = m.at("/objects/0/parts/0");
        List<String> partFields = new ArrayList<>();
        p.fieldNames().forEachRemaining(partFields::add);
        assertThat(partFields).containsExactly("no", "key", "records", "bytes", "sha256", "firstId", "lastId", "sidecar");
        assertThat(p.get("key").asText()).isEqualTo("data/activity_audit/part-000001.jsonl.zst");
        assertThat(p.get("bytes").asLong()).isEqualTo(1001);
        assertThat(p.get("sha256").asText()).isEqualTo(SHA_A);
        assertThat(p.get("firstId").asText()).isEqualTo("101");
        assertThat(p.get("lastId").asText()).isEqualTo("130");
        assertThat(p.at("/sidecar/key").asText()).isEqualTo("data/activity_audit/part-000001.ids.jsonl.zst");
        assertThat(p.at("/sidecar/bytes").asLong()).isEqualTo(201);
        assertThat(p.at("/sidecar/sha256").asText()).isEqualTo(SHA_B);
        assertThat(names(m.at("/environment"))).containsExactly("code");
        assertThat(names(m.at("/scope"))).containsExactly("customer", "business", "site", "regionIds");
        assertThat(names(m.at("/scope/customer"))).containsExactly("coreId", "name");
        assertThat(names(m.at("/scope/business"))).containsExactly("coreId", "name");
        assertThat(names(m.at("/scope/site"))).containsExactly("mode");
        assertThat(names(m.at("/source"))).containsExactly("service", "dbType", "database", "object", "identity",
                "schemaFingerprint");
        assertThat(names(m.at("/config"))).containsExactly("configId", "version", "dateField", "windowLower", "cutoff",
                "cutoffTimeZone", "conditions");
        assertThat(names(m.at("/serialization"))).containsExactly("format", "compression", "typeConvention", "hash");
        assertThat(names(m.at("/objects/0"))).containsExactly("name", "folder", "role", "recordCount", "parts");
        assertThat(names(m.at("/objects/1"))).containsExactly("name", "folder", "role", "parent", "fk", "recordCount",
                "parts");
        assertThat(names(p.get("sidecar"))).containsExactly("key", "bytes", "sha256");
        assertThat(names(m.at("/counts"))).containsExactly("eligible", "extracted", "unresolvedScopeExcluded");
        assertThat(names(m.at("/tool"))).containsExactly("name", "version");
        assertThat(m.at("/objects/0/folder").asText()).isEqualTo("activity_audit");
        assertThat(m.at("/objects/1/name").asText()).isEqualTo("activity_audit_change");
        assertThat(m.at("/objects/1/folder").asText()).isEqualTo(ObjectFolderName.of("activity_audit_change"))
                .hasSize(18);
        assertThat(m.at("/objects/1/parts/0/key").asText())
                .isEqualTo("data/" + ObjectFolderName.of("activity_audit_change") + "/part-000001.jsonl.zst");
        assertThat(m.at("/objects/1/role").asText()).isEqualTo("CHILD");
        assertThat(m.at("/objects/1/parent").asText()).isEqualTo("activity_audit");
        assertThat(m.at("/objects/1/fk").asText()).isEqualTo("audit_id");
        assertThat(m.at("/counts/unresolvedScopeExcluded").asLong()).isEqualTo(312);
        assertThat(m.at("/tool/name").asText()).isEqualTo("darp");
    }

    @Test
    void aSpecificSiteAndAMongoSourceAreWrittenAsDocumented() throws Exception {
        ManifestData base = data(List.of(main(List.of(part(1, 3)))));
        ManifestData mongo = new ManifestData(base.executionId(), base.createdAt(), base.environmentCode(),
                new ManifestData.Scope(base.scope().customer(), base.scope().business(), ManifestData.Site.specific(112),
                        List.of()),
                new ManifestData.Source("ipd-clinical", "MONGODB", "clinical", "audit_events", "_id",
                        "sha256:" + "d".repeat(64)),
                base.config(), base.objects(), base.counts(), base.tool());
        JsonNode m = parse(ManifestBuilder.build(mongo));
        assertThat(m.at("/scope/site/mode").asText()).isEqualTo("SPECIFIC");
        assertThat(m.at("/scope/site/coreId").asLong()).isEqualTo(112);
        assertThat(m.at("/scope/regionIds").isArray()).isTrue();
        assertThat(m.at("/serialization/typeConvention").asText()).isEqualTo("mongo-canonical-extended-json-v2");
    }

    @Test
    void theManifestIsUtf8WithoutBomLfOnlyAndEndsWithALineFeed() throws Exception {
        ManifestData d = data(List.of(main(List.of(part(1, 3)))));
        ManifestData arabic = new ManifestData(d.executionId(), d.createdAt(), d.environmentCode(),
                new ManifestData.Scope(new ManifestData.Party(1, "عميل €"), d.scope().business(), d.scope().site(),
                        d.scope().regionIds()), d.source(), d.config(), d.objects(), d.counts(), d.tool());
        byte[] bytes = ManifestBuilder.build(arabic);
        assertThat(ArchiveText.violations(bytes)).isEmpty();
        assertThat(bytes).doesNotContain((byte) '\r');
        assertThat(bytes[bytes.length - 1]).isEqualTo((byte) '\n');
        assertThat(new String(bytes, StandardCharsets.UTF_8)).contains("عميل €");
    }

    @Test
    void theSameInputGivesTheSameBytes() {
        ManifestData d = data(List.of(main(List.of(part(1, 3), part(2, 4)))));
        assertThat(ManifestBuilder.build(d)).isEqualTo(ManifestBuilder.build(d));
    }

    @Test
    void noRecordContentEverReachesTheManifest() throws Exception {
        // The records below carry sentinel text; the manifest is built from the part facts only.
        String sentinel = "SENTINEL-PATIENT-NAME-9f3a";
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("t09-manifest");
        try {
            com.lifetrenz.darp.storage.LocalArchiveStorage storage = new com.lifetrenz.darp.storage.LocalArchiveStorage(dir);
            ArchiveLayout layout = ArchiveLayout.of("local", 1, 11, null, 3, 1);
            PartSetWriter set = PartSetWriters.open(storage, layout, "activity_audit", PartWriterTest.BIG);
            for (int i = 1; i <= 3; i++) {
                set.append("{\"id\":" + i + ",\"patient\":\"" + sentinel + i + "\"}", RecordIdentity.ofPg((long) i));
            }
            byte[] manifest = ManifestBuilder.build(data(List.of(main(set.finish()))));
            String text = new String(manifest, StandardCharsets.UTF_8);
            assertThat(text).doesNotContain("SENTINEL").doesNotContain("patient").doesNotContain("record-");
        } finally {
            try (var walk = java.nio.file.Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    /** Each bad value is put into several text fields; the refusal must be for the credential rule and must not repeat it. */
    @Test
    void aValueThatLooksLikeAConnectionStringOrACredentialIsRefusedAndTheErrorDoesNotRepeatIt() {
        ManifestData d = data(List.of(main(List.of(part(1, 3)))));
        // Built from parts so the repository secrets scan does not take these test inputs for real credentials.
        String key = "pass" + "word";
        String[] bad = {"jdbc:postgresql:" + "//127.0.0.1:55433/ipd", "mongodb:" + "//u:x" + "@h/db", "host=x " + key + "=abc",
                "pwd" + "=abc", "Pass" + "word: abc", "sec" + "ret=abc", "to" + "ken=abc"};
        List<java.util.function.Function<String, ManifestData>> places = List.of(
                v -> with(d, d.executionId(), v, d.scope(), d.source(), d.config(), d.tool()),
                v -> with(d, d.executionId(), d.environmentCode(), d.scope(),
                        new ManifestData.Source("ipd-service", "POSTGRESQL", v, "public.t", "id", "sha256:x"), d.config(),
                        d.tool()),
                v -> with(d, d.executionId(), d.environmentCode(), d.scope(),
                        new ManifestData.Source("ipd-service", "POSTGRESQL", "ipd", v, "id", "sha256:x"), d.config(), d.tool()),
                v -> with(d, d.executionId(), d.environmentCode(),
                        new ManifestData.Scope(new ManifestData.Party(1, v), d.scope().business(), d.scope().site(),
                                d.scope().regionIds()), d.source(), d.config(), d.tool()),
                v -> with(d, d.executionId(), d.environmentCode(), d.scope(), d.source(),
                        new ManifestData.Config(v, 1, "f", null, d.createdAt(), "UTC", "{}"), d.tool()),
                v -> with(d, d.executionId(), d.environmentCode(), d.scope(), d.source(), d.config(),
                        new ManifestData.Tool("darp", v)),
                v -> with(d, v, d.environmentCode(), d.scope(), d.source(), d.config(), d.tool()));
        int checked = 0;
        for (String value : bad) {
            for (java.util.function.Function<String, ManifestData> place : places) {
                ManifestData candidate = place.apply(value);
                assertThatThrownBy(() -> ManifestBuilder.build(candidate)).isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("connection string or a credential").hasMessageNotContaining(value)
                        .hasMessageNotContaining("abc").hasMessageNotContaining("127.0.0.1");
                checked++;
            }
        }
        assertThat(checked).isEqualTo(bad.length * places.size());
        // the value is not echoed by any other refusal either
        assertThatThrownBy(() -> ManifestBuilder.build(with(d, d.executionId(), "http://x", d.scope(), d.source(),
                d.config(), d.tool()))).isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("http");
    }

    private static ManifestData with(ManifestData d, String executionId, String env, ManifestData.Scope scope,
            ManifestData.Source source, ManifestData.Config config, ManifestData.Tool tool) {
        return new ManifestData(executionId, d.createdAt(), env, scope, source, config, d.objects(), d.counts(), tool);
    }

    @Test
    void anOrdinaryNameIsNotMistakenForACredential() throws Exception {
        ManifestData d = data(List.of(main(List.of(part(1, 3)))));
        JsonNode m = parse(ManifestBuilder.build(with(d, d.executionId(), d.environmentCode(),
                new ManifestData.Scope(new ManifestData.Party(1, "Tokens and Passwords Ltd"), d.scope().business(),
                        d.scope().site(), d.scope().regionIds()), d.source(), d.config(), d.tool())));
        assertThat(m.at("/scope/customer/name").asText()).isEqualTo("Tokens and Passwords Ltd");
    }

    @Test
    void thePartKeysMustLieInTheFolderOfTheObjectAndTwoObjectsCannotShareAName() {
        ManifestData.ObjectEntry wrongFolder = new ManifestData.ObjectEntry("activity_audit_change", "CHILD",
                "activity_audit", "audit_id", List.of(part("activity_audit_change", 1, 5)));
        assertThatThrownBy(() -> ManifestBuilder.build(data(List.of(main(List.of(part(1, 3))), wrongFolder))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("folder");
        ManifestData.ObjectEntry sameName = new ManifestData.ObjectEntry("activity_audit", "CHILD", "activity_audit",
                "audit_id", List.of());
        assertThatThrownBy(() -> ManifestBuilder.build(data(List.of(main(List.of(part(1, 3))), sameName))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- a missing value is a clear IllegalArgumentException, never a NullPointerException ---------------------------------

    @Test
    void aMissingValueAnywhereInTheManifestDataIsAClearIllegalArgumentException() {
        ManifestData d = data(List.of(main(List.of(part(1, 3)))));
        ManifestData.Scope sc = d.scope();
        ManifestData.Source so = d.source();
        ManifestData.Config cf = d.config();
        List<ManifestData> broken = new ArrayList<>();
        List<String> what = new ArrayList<>();
        broken.add(null);
        broken.add(new ManifestData(null, d.createdAt(), "local", sc, so, cf, d.objects(), d.counts(), d.tool()));
        broken.add(new ManifestData("000001", null, "local", sc, so, cf, d.objects(), d.counts(), d.tool()));
        broken.add(new ManifestData("000001", d.createdAt(), null, sc, so, cf, d.objects(), d.counts(), d.tool()));
        broken.add(new ManifestData("000001", d.createdAt(), "local", null, so, cf, d.objects(), d.counts(), d.tool()));
        broken.add(new ManifestData("000001", d.createdAt(), "local", sc, null, cf, d.objects(), d.counts(), d.tool()));
        broken.add(new ManifestData("000001", d.createdAt(), "local", sc, so, null, d.objects(), d.counts(), d.tool()));
        broken.add(new ManifestData("000001", d.createdAt(), "local", sc, so, cf, null, d.counts(), d.tool()));
        broken.add(new ManifestData("000001", d.createdAt(), "local", sc, so, cf, d.objects(), null, d.tool()));
        broken.add(new ManifestData("000001", d.createdAt(), "local", sc, so, cf, d.objects(), d.counts(), null));
        broken.add(with(d, "000001", "local", new ManifestData.Scope(null, sc.business(), sc.site(), sc.regionIds()), so, cf,
                d.tool()));
        broken.add(with(d, "000001", "local", new ManifestData.Scope(sc.customer(), null, sc.site(), sc.regionIds()), so, cf,
                d.tool()));
        broken.add(with(d, "000001", "local", new ManifestData.Scope(sc.customer(), sc.business(), null, sc.regionIds()),
                so, cf, d.tool()));
        broken.add(with(d, "000001", "local", new ManifestData.Scope(sc.customer(), sc.business(), sc.site(), null), so, cf,
                d.tool()));
        broken.add(with(d, "000001", "local", sc, so, new ManifestData.Config("c", 1, "f", null, null, "UTC", "{}"), d.tool()));
        broken.add(with(d, "000001", "local", sc, so, new ManifestData.Config("c", 1, "f", null, d.createdAt(), "UTC", null),
                d.tool()));
        broken.add(with(d, "000001", "local", sc, so, new ManifestData.Config("c", 1, "f", null, d.createdAt(), null, "{}"),
                d.tool()));
        broken.add(new ManifestData("000001", d.createdAt(), "local", sc, so, cf,
                java.util.Arrays.asList((ManifestData.ObjectEntry) null), d.counts(), d.tool()));
        broken.add(new ManifestData("000001", d.createdAt(), "local", sc, so, cf,
                List.of(new ManifestData.ObjectEntry("activity_audit", "MAIN", null, null, null)), d.counts(), d.tool()));
        broken.add(new ManifestData("000001", d.createdAt(), "local", sc, so, cf,
                List.of(new ManifestData.ObjectEntry("activity_audit", null, null, null, List.of())), d.counts(), d.tool()));
        broken.add(new ManifestData("000001", d.createdAt(), "local", sc, so, cf,
                List.of(new ManifestData.ObjectEntry(null, "MAIN", null, null, List.of())), d.counts(), d.tool()));
        broken.add(new ManifestData("000001", d.createdAt(), "local", sc, so, cf,
                List.of(main(java.util.Arrays.asList((PartInfo) null))), d.counts(), d.tool()));
        for (ManifestData candidate : broken) {
            assertThatThrownBy(() -> ManifestBuilder.build(candidate)).isInstanceOf(IllegalArgumentException.class)
                    .isNotInstanceOf(NullPointerException.class).hasMessageContaining("missing");
            what.add("x");
        }
        assertThat(what).hasSize(broken.size());
    }

    @Test
    void aPartInfoWithAMissingValueIsRefusedWhereItIsBuiltWithTheNameOfTheValue() {
        PartInfo ok = part(1, 3);
        assertThatThrownBy(() -> new PartInfo(1, ok.dataKey(), ok.dataRelativeKey(), 1, SHA_A, ok.sidecarKey(),
                ok.sidecarRelativeKey(), 1, SHA_B, 3, 150, null, ok.lastId())).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("firstId");
        assertThatThrownBy(() -> new PartInfo(1, ok.dataKey(), ok.dataRelativeKey(), 1, SHA_A, ok.sidecarKey(),
                ok.sidecarRelativeKey(), 1, SHA_B, 3, 150, ok.firstId(), null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("lastId");
        assertThatThrownBy(() -> new PartInfo(1, null, ok.dataRelativeKey(), 1, SHA_A, ok.sidecarKey(),
                ok.sidecarRelativeKey(), 1, SHA_B, 3, 150, ok.firstId(), ok.lastId()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("dataKey");
        assertThatThrownBy(() -> new PartInfo(1, ok.dataKey(), ok.dataRelativeKey(), 1, null, ok.sidecarKey(),
                ok.sidecarRelativeKey(), 1, SHA_B, 3, 150, ok.firstId(), ok.lastId()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("dataSha256");
    }

    @Test
    void checksumEntriesWithAMissingValueAreAClearRefusal() {
        assertThatThrownBy(() -> ChecksumsWriter.entriesFor(null, SHA_A)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChecksumsWriter.entriesFor(List.of(main(List.of(part(1, 3)))), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChecksumsWriter.render(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChecksumsWriter.render(java.util.Arrays.asList((ChecksumsWriter.Entry) null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anObjectWithNoRecordsHasCountZeroAndNoParts() throws Exception {
        JsonNode m = parse(ManifestBuilder.build(data(List.of(main(List.of()),
                new ManifestData.ObjectEntry("activity_audit_change", "CHILD", "activity_audit", "audit_id", List.of())))));
        assertThat(m.at("/objects/0/recordCount").asLong()).isZero();
        assertThat(m.at("/objects/0/parts").isArray()).isTrue();
        assertThat(m.at("/objects/0/parts").size()).isZero();
        assertThat(m.at("/objects/1/recordCount").asLong()).isZero();
    }

    @Test
    void partsMustBeNumberedFromOneWithoutGapsAndKeysMustBeUnique() {
        assertThatThrownBy(() -> ManifestBuilder.build(data(List.of(main(List.of(part(2, 3)))))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("part");
        assertThatThrownBy(() -> ManifestBuilder.build(data(List.of(main(List.of(part(1, 3), part(3, 3)))))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestBuilder.build(data(List.of(main(List.of(part(1, 3), part(1, 3)))))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rolesParentsAndNamesAreChecked() {
        assertThatThrownBy(() -> ManifestBuilder.build(data(List.of(
                new ManifestData.ObjectEntry("x", "CHILD", null, null, List.of())))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestBuilder.build(data(List.of(
                new ManifestData.ObjectEntry("x", "OTHER", null, null, List.of())))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestBuilder.build(data(List.of(
                new ManifestData.ObjectEntry("x", "MAIN", "p", "f", List.of())))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestBuilder.build(data(List.of(main(List.of()), main(List.of())))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManifestBuilder.build(data(List.of())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void conditionsMustBeValidJsonAndAreEmbeddedAsJson() throws Exception {
        ManifestData d = data(List.of(main(List.of(part(1, 3)))));
        ManifestData withConditions = new ManifestData(d.executionId(), d.createdAt(), d.environmentCode(), d.scope(),
                d.source(), new ManifestData.Config("cfg-1", 3, "activity_timestamp", null,
                        Instant.parse("2026-11-12T00:00:00Z"), "UTC",
                        "{\"all\":[{\"field\":\"status\",\"operator\":\"EQ\",\"values\":[\"DONE\"]}]}"),
                d.objects(), d.counts(), d.tool());
        JsonNode m = parse(ManifestBuilder.build(withConditions));
        assertThat(m.at("/config/windowLower").isNull()).isTrue();
        assertThat(m.at("/config/conditions/all/0/operator").asText()).isEqualTo("EQ");
        assertThatThrownBy(() -> ManifestBuilder.build(new ManifestData(d.executionId(), d.createdAt(),
                d.environmentCode(), d.scope(), d.source(), new ManifestData.Config("c", 1, "f", null, d.createdAt(), "UTC",
                        "{not json"), d.objects(), d.counts(), d.tool()))).isInstanceOf(IllegalArgumentException.class);
    }
}
