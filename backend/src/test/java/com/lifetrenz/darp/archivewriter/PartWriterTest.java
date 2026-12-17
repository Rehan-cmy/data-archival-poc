package com.lifetrenz.darp.archivewriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.luben.zstd.Zstd;
import com.lifetrenz.darp.archiveformat.RecordHasher;
import com.lifetrenz.darp.archiveformat.RecordIdentity;
import com.lifetrenz.darp.storage.ArchiveKeyExistsException;
import com.lifetrenz.darp.storage.ArchiveStorage;
import com.lifetrenz.darp.storage.ArchiveText;
import com.lifetrenz.darp.storage.LocalArchiveStorage;
import com.lifetrenz.darp.storage.ObjectInfo;
import com.lifetrenz.darp.storage.TempObject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One part: data file and sidecar written together, never held in memory, never published when anything failed. */
class PartWriterTest {

    static final PartLimits BIG = new PartLimits(1_000_000, 1L << 40, 6);
    static final String OBJECT = "activity_audit";

    @TempDir
    Path root;
    LocalArchiveStorage storage;
    ArchiveLayout layout;

    @BeforeEach
    void setUp() throws IOException {
        storage = new LocalArchiveStorage(root);
        layout = ArchiveLayout.of("local", 1, 11, null, 3, 1);
    }

    static String line(int i) {
        return "{\"id\":" + i + ",\"name\":\"record-" + i + "\"}";
    }

    static RecordIdentity id(long i) {
        return RecordIdentity.ofPg(i);
    }

    PartWriter writer(int partNo, PartLimits limits) {
        return new PartWriter(storage, layout, OBJECT, partNo, limits);
    }

    Path file(String key) {
        return root.resolve(key.replace('/', java.io.File.separatorChar));
    }

    @Test
    void aWrittenPartIsOneZstdFrameWithAContentChecksumAndHoldsTheLinesInOrder() throws Exception {
        PartInfo part;
        try (PartWriter writer = writer(1, BIG)) {
            for (int i = 1; i <= 5; i++) {
                writer.append(line(i), id(i));
            }
            writer.finish();
            part = writer.publish();
        }
        Path data = file(part.dataKey());
        byte[] plain = ArchiveCheck.decompressSingleFrameWithChecksum(data);
        assertThat(ArchiveCheck.textLines(plain, "data")).containsExactly(line(1), line(2), line(3), line(4), line(5));
        assertThat(part.records()).isEqualTo(5);
        assertThat(part.uncompressedBytes()).isEqualTo(plain.length);
        assertThat(part.dataBytes()).isEqualTo(Files.size(data));
        assertThat(part.dataKey()).isEqualTo(layout.dataPartKey(OBJECT, 1));
        assertThat(part.dataRelativeKey()).isEqualTo("data/activity_audit/part-000001.jsonl.zst");
        assertThat(part.sidecarRelativeKey()).isEqualTo("data/activity_audit/part-000001.ids.jsonl.zst");
        assertThat(part.firstId().json()).isEqualTo("1");
        assertThat(part.lastId().json()).isEqualTo("5");
    }

    @Test
    void theChecksumCoversTheCompressedBytesAsStoredOnDisk() throws Exception {
        PartInfo part = writeParts(3).get(0);
        assertThat(part.dataSha256()).isEqualTo(ArchiveCheck.sha256(Files.readAllBytes(file(part.dataKey()))));
        assertThat(part.sidecarSha256()).isEqualTo(ArchiveCheck.sha256(Files.readAllBytes(file(part.sidecarKey()))));
        assertThat(part.sidecarBytes()).isEqualTo(Files.size(file(part.sidecarKey())));
        assertThat(storage.head(part.dataKey()).orElseThrow().sha256()).isEqualTo(part.dataSha256());
    }

    private List<PartInfo> writeParts(int records) throws IOException {
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, BIG);
        for (int i = 1; i <= records; i++) {
            set.append(line(i), id(i));
        }
        return set.finish();
    }

    @Test
    void theSidecarMatchesTheDataOneToOneInTheSameOrder() throws Exception {
        PartInfo part = writeParts(50).get(0);
        ArchiveCheck.sidecarMatchesData(file(part.dataKey()), file(part.sidecarKey()));
    }

    @Test
    void aFixedKnownHashFailsTheBuildIfTheFormatChangesByAccident() throws Exception {
        // Both hashes were calculated outside this code base with: printf '%s' '<line>' | sha256sum
        String pgLine = "{\"id\":1,\"name\":\"a\"}";
        String mongoLine = "{\"_id\":{\"$oid\":\"507f1f77bcf86cd799439011\"},\"v\":{\"$numberInt\":\"5\"}}";
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, BIG);
        set.append(pgLine, id(1));
        PartInfo pg = set.finish().get(0);
        assertThat(ArchiveCheck.textLines(ArchiveCheck.decompressSingleFrameWithChecksum(file(pg.sidecarKey())), "s"))
                .containsExactly("{\"id\":1,\"h\":\"7f0fc1050a42a0cb28309f997dc4e3885be66f7a0436945c98f778edc24e01f4\",\"n\":1}");

        ArchiveLayout other = ArchiveLayout.of("local", 1, 11, null, 3, 2);
        PartSetWriter mongo = PartSetWriters.open(storage, other, "coll", BIG);
        mongo.append(mongoLine, RecordIdentity.ofMongo(new org.bson.BsonObjectId(
                new org.bson.types.ObjectId("507f1f77bcf86cd799439011"))));
        PartInfo m = mongo.finish().get(0);
        assertThat(ArchiveCheck.textLines(ArchiveCheck.decompressSingleFrameWithChecksum(file(m.sidecarKey())), "s"))
                .containsExactly("{\"id\":{\"$oid\":\"507f1f77bcf86cd799439011\"},\"h\":\"9d434d6c08acce811b19a9f40ca8e8b19b0a25e30a6c3c87c4b3817be73f56cd\",\"n\":1}");
    }

    @Test
    void theHashIsOfTheStoredLineBytesWithoutTheLineFeedAndLinesWithNonAsciiAreHashedAsUtf8() throws Exception {
        String arabic = "{\"id\":1,\"n\":\"مرحبا €😀\"}";
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, BIG);
        set.append(arabic, id(1));
        PartInfo part = set.finish().get(0);
        byte[] plain = ArchiveCheck.decompressSingleFrameWithChecksum(file(part.dataKey()));
        assertThat(plain).isEqualTo((arabic + "\n").getBytes(StandardCharsets.UTF_8));
        String sidecar = ArchiveCheck.textLines(ArchiveCheck.decompressSingleFrameWithChecksum(file(part.sidecarKey())),
                "s").get(0);
        assertThat(sidecar).contains("\"h\":\"" + RecordHasher.hash(arabic.getBytes(StandardCharsets.UTF_8)) + "\"");
        ArchiveCheck.sidecarMatchesData(file(part.dataKey()), file(part.sidecarKey()));
    }

    @Test
    void theSidecarLineNumberStartsAtTheConfiguredFirstNumberAndCountsUp() throws Exception {
        PartInfo part = writeParts(3).get(0);
        List<String> lines = ArchiveCheck.textLines(
                ArchiveCheck.decompressSingleFrameWithChecksum(file(part.sidecarKey())), "s");
        assertThat(lines.get(0)).endsWith("\"n\":1}");
        assertThat(lines.get(2)).startsWith("{\"id\":3,").endsWith("\"n\":3}");
    }

    @Test
    void everyTextOutputIsLfOnlyWithoutBomOrCarriageReturn() throws Exception {
        PartInfo part = writeParts(100).get(0);
        for (String key : List.of(part.dataKey(), part.sidecarKey())) {
            byte[] plain = ArchiveCheck.decompressSingleFrameWithChecksum(file(key));
            assertThat(ArchiveText.violations(plain)).isEmpty();
            assertThat(plain).doesNotContain((byte) '\r');
            assertThat(plain[plain.length - 1]).isEqualTo((byte) '\n');
        }
    }

    @Test
    void aRecordWithAnEscapedCarriageReturnTextIsFineButARealOneIsRefused() throws Exception {
        PartSetWriter ok = PartSetWriters.open(storage, layout, OBJECT, BIG);
        ok.append("{\"id\":1,\"v\":\"a\\r\\nb\"}", id(1));
        PartInfo part = ok.finish().get(0);
        assertThat(ArchiveCheck.textLines(ArchiveCheck.decompressSingleFrameWithChecksum(file(part.dataKey())), "d"))
                .containsExactly("{\"id\":1,\"v\":\"a\\r\\nb\"}");

        // a real carriage return, or a real line feed, inside a record is refused: the part fails and nothing is published
        ArchiveLayout other = ArchiveLayout.of("local", 1, 11, null, 3, 2);
        for (String real : new String[] {"{\"id\":1,\"v\":\"a\rb\"}", "{\"id\":1,\"v\":\"a\r\nb\"}", "{\"id\":1,\"v\":\"a\nb\"}",
                "{\"id\":1}\r"}) {
            PartSetWriter set = PartSetWriters.open(storage, other, OBJECT, BIG);
            assertThatThrownBy(() -> set.append(real, id(1))).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("CR or LF");
            assertThat(set.isFailed()).isTrue();
            assertThat(storage.list(other.prefix())).isEmpty();
        }
        assertThat(leftovers()).isEmpty();
    }

    @Test
    void aPartIsSmallerThanTheLimitAndAnExactFitStaysThenOneMoreRolls() throws Exception {
        int lineBytes = line(1).length() + 1; // ids 1..9 all have the same length
        PartLimits limits = new PartLimits(1000, 3L * lineBytes, 6);
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, limits);
        for (int i = 1; i <= 7; i++) {
            set.append(line(i), id(i));
        }
        List<PartInfo> parts = set.finish();
        assertThat(parts).extracting(PartInfo::records).containsExactly(3L, 3L, 1L);
        assertThat(parts).extracting(PartInfo::uncompressedBytes).containsExactly(3L * lineBytes, 3L * lineBytes,
                (long) lineBytes);
    }

    @Test
    void aPartRollsAtTheRecordLimit() throws Exception {
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, new PartLimits(4, 1L << 40, 6));
        for (int i = 1; i <= 9; i++) {
            set.append(line(i), id(i));
        }
        List<PartInfo> parts = set.finish();
        assertThat(parts).extracting(PartInfo::records).containsExactly(4L, 4L, 1L);
        assertThat(parts).extracting(PartInfo::partNo).containsExactly(1, 2, 3);
        assertThat(parts).extracting(p -> p.firstId().json()).containsExactly("1", "5", "9");
        assertThat(parts).extracting(p -> p.lastId().json()).containsExactly("4", "8", "9");
        assertThat(parts.get(1).dataKey()).isEqualTo(layout.dataPartKey(OBJECT, 2));
    }

    @Test
    void aRecordIsNeverSplitAcrossParts() throws Exception {
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, new PartLimits(1000, 60, 6));
        for (int i = 1; i <= 20; i++) {
            set.append(line(i), id(i));
        }
        List<String> all = new java.util.ArrayList<>();
        for (PartInfo part : set.finish()) {
            all.addAll(ArchiveCheck.textLines(ArchiveCheck.decompressSingleFrameWithChecksum(file(part.dataKey())), "d"));
        }
        assertThat(all).hasSize(20);
        for (int i = 1; i <= 20; i++) {
            assertThat(all.get(i - 1)).isEqualTo(line(i));
        }
    }

    @Test
    void aSingleRecordLargerThanTheLimitGetsItsOwnPart() throws Exception {
        String huge = "{\"id\":2,\"v\":\"" + "x".repeat(500) + "\"}";
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, new PartLimits(1000, 100, 6));
        set.append(line(1), id(1));
        set.append(huge, id(2));
        set.append(line(3), id(3));
        List<PartInfo> parts = set.finish();
        assertThat(parts).extracting(PartInfo::records).containsExactly(1L, 1L, 1L);
        assertThat(parts.get(1).uncompressedBytes()).isEqualTo(huge.length() + 1);
        assertThat(ArchiveCheck.textLines(ArchiveCheck.decompressSingleFrameWithChecksum(file(parts.get(1).dataKey())),
                "d")).containsExactly(huge);
    }

    @Test
    void aHugeFirstRecordIsAlsoAPartOnItsOwn() throws Exception {
        String huge = "{\"id\":1,\"v\":\"" + "x".repeat(500) + "\"}";
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, new PartLimits(1000, 100, 6));
        set.append(huge, id(1));
        set.append(line(2), id(2));
        assertThat(set.finish()).extracting(PartInfo::records).containsExactly(1L, 1L);
    }

    @Test
    void acceptsTellsTheCallerWhetherTheNextRecordStillFits() throws Exception {
        int lineBytes = line(1).length() + 1;
        try (PartWriter writer = writer(1, new PartLimits(2, 10L * lineBytes, 6))) {
            assertThat(writer.accepts("x".repeat(10_000))).as("an empty part takes any record").isTrue();
            writer.append(line(1), id(1));
            assertThat(writer.accepts(line(2))).isTrue();
            writer.append(line(2), id(2));
            assertThat(writer.accepts(line(3))).as("record limit").isFalse();
            assertThatThrownBy(() -> writer.append(line(3), id(3))).isInstanceOf(IllegalStateException.class);
            assertThat(writer.records()).as("the refused record was not written").isEqualTo(2);
        }
    }

    @Test
    void anObjectWithNoRecordsWritesNoPartAndNoFile() throws Exception {
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, BIG);
        assertThat(set.finish()).isEmpty();
        assertThat(storage.list("")).isEmpty();
        try (PartWriter writer = writer(1, BIG)) {
            assertThatThrownBy(writer::finish).isInstanceOf(IllegalStateException.class);
        }
        assertThat(storage.list("")).isEmpty();
    }

    @Test
    void twoPhaseTheClosedPartHasTempKeysAndFinalKeysAppearOnlyAtPublish() throws Exception {
        try (PartWriter writer = writer(1, BIG)) {
            writer.append(line(1), id(1));
            writer.append(line(2), id(2));
            ClosedPart closed = writer.finish();
            assertThat(storage.exists(layout.dataPartKey(OBJECT, 1))).isFalse();
            assertThat(storage.exists(layout.sidecarKey(OBJECT, 1))).isFalse();
            assertThat(Files.isRegularFile(file(closed.dataTempKey()))).isTrue();
            assertThat(Files.isRegularFile(file(closed.sidecarTempKey()))).isTrue();
            assertThat(closed.records()).isEqualTo(2);
            PartInfo part = writer.publish();
            assertThat(part.dataSha256()).isEqualTo(closed.dataSha256());
            assertThat(part.dataBytes()).isEqualTo(closed.dataBytes());
            assertThat(part.sidecarSha256()).isEqualTo(closed.sidecarSha256());
            assertThat(part.sidecarBytes()).isEqualTo(closed.sidecarBytes());
            assertThat(Files.exists(file(closed.dataTempKey()))).isFalse();
            assertThat(storage.list("")).containsExactlyInAnyOrder(part.dataKey(), part.sidecarKey());
        }
    }

    @Test
    void publishBeforeFinishIsRefused() throws Exception {
        try (PartWriter writer = writer(1, BIG)) {
            writer.append(line(1), id(1));
            assertThatThrownBy(writer::publish).isInstanceOf(IllegalStateException.class);
        }
        assertThat(storage.list("")).isEmpty();
    }

    // ---- refused records and failed writes: the part fails and is never published -------------------------------

    @Test
    void aRefusedLineFailsThePartAndNothingIsEverPublished() throws Exception {
        for (String bad : new String[] {"a\nb", "a\rb", "", "{\"x\":\"\ud800\"}", "﻿{\"id\":1}"}) {
            PartWriter writer = writer(1, BIG);
            writer.append(line(1), id(1));
            assertThatThrownBy(() -> writer.append(bad, id(2))).isInstanceOf(IllegalArgumentException.class);
            assertThat(writer.isFailed()).isTrue();
            assertThatThrownBy(writer::finish).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(writer::publish).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> writer.append(line(3), id(3))).isInstanceOf(IllegalStateException.class);
            writer.close();
            assertThat(storage.list("")).as("nothing published for " + bad.length()).isEmpty();
            assertThat(leftovers()).as("no temp file is left").isEmpty();
        }
    }

    @Test
    void aMissingIdentityFailsThePart() throws Exception {
        PartWriter writer = writer(1, BIG);
        assertThatThrownBy(() -> writer.append(line(1), null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("identity");
        assertThat(writer.isFailed()).isTrue();
        writer.close();
        assertThat(storage.list("")).isEmpty();
    }

    @Test
    void numericIdentitiesMustIncreaseStrictly() throws Exception {
        PartWriter writer = writer(1, BIG);
        writer.append(line(5), id(5));
        assertThatThrownBy(() -> writer.append(line(5), id(5))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("increas");
        assertThat(writer.isFailed()).isTrue();
        writer.close();
        PartWriter lower = writer(1, BIG);
        lower.append(line(5), id(5));
        assertThatThrownBy(() -> lower.append(line(4), id(4))).isInstanceOf(IllegalArgumentException.class);
        lower.close();
        assertThat(storage.list("")).isEmpty();
    }

    @Test
    void aFailureInTheRecordSourceAbortsThePartSetAndLaterPartsAreNotWritten() throws Exception {
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, new PartLimits(2, 1L << 40, 6));
        set.append(line(1), id(1));
        set.append(line(2), id(2));
        set.append(line(3), id(3)); // part 1 is published, part 2 is open
        assertThatThrownBy(() -> set.append("a\nb", id(4))).isInstanceOf(IllegalArgumentException.class);
        assertThat(set.isFailed()).isTrue();
        assertThatThrownBy(() -> set.append(line(5), id(5))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(set::finish).isInstanceOf(IllegalStateException.class);
        set.abort();
        assertThat(set.published()).hasSize(1);
        assertThat(storage.list("")).containsExactlyInAnyOrder(layout.dataPartKey(OBJECT, 1),
                layout.sidecarKey(OBJECT, 1));
        assertThat(leftovers()).isEmpty();
    }

    @Test
    void anAbortedPartSetWithoutAFailureLeavesNoOpenPart() throws Exception {
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, BIG);
        set.append(line(1), id(1));
        set.abort();
        assertThat(storage.list("")).isEmpty();
        assertThat(leftovers()).isEmpty();
        assertThatThrownBy(() -> set.append(line(2), id(2))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aFailedWriteFailsThePartAndNothingIsPublished() throws Exception {
        FaultyStorage faulty = new FaultyStorage(storage, 200, false);
        PartWriter writer = new PartWriter(faulty, layout, OBJECT, 1, BIG);
        Random random = new Random(1);
        assertThatThrownBy(() -> {
            for (int i = 1; i < 10_000; i++) {
                writer.append("{\"id\":" + i + ",\"v\":\"" + Long.toHexString(random.nextLong()) + "\"}", id(i));
            }
            writer.finish();
        }).isInstanceOf(IOException.class);
        assertThat(writer.isFailed()).isTrue();
        assertThatThrownBy(writer::publish).isInstanceOf(IllegalStateException.class);
        writer.close();
        assertThat(storage.list("")).isEmpty();
        assertThat(leftovers()).isEmpty();
    }

    @Test
    void aFailedPublishOfTheSidecarFailsThePartKeepsTheSidecarTempAndCanBeSettled() throws Exception {
        FaultyStorage faulty = new FaultyStorage(storage, Long.MAX_VALUE, true);
        PartWriter writer = new PartWriter(faulty, layout, OBJECT, 1, BIG);
        writer.append(line(1), id(1));
        ClosedPart closed = writer.finish();
        assertThatThrownBy(writer::publish).isInstanceOf(IOException.class);
        assertThat(writer.isFailed()).isTrue();
        writer.close();
        // The data file is published and cannot be removed; the sidecar was not published and its temp is KEPT so the part
        // can be settled from its PUBLISHING record (PartSettler).
        assertThat(storage.list("")).containsExactly(layout.dataPartKey(OBJECT, 1));
        assertThat(Files.isRegularFile(file(closed.sidecarTempKey()))).as("sidecar temp kept").isTrue();
        assertThat(Files.exists(file(closed.dataTempKey()))).as("the data temp was moved by the publish").isFalse();
        PartInfo settled = PartSettler.settle(storage, layout, closed);
        assertThat(storage.list("")).containsExactlyInAnyOrder(layout.dataPartKey(OBJECT, 1), layout.sidecarKey(OBJECT, 1));
        ArchiveCheck.sidecarMatchesData(file(settled.dataKey()), file(settled.sidecarKey()));
        assertThat(leftovers()).isEmpty();
    }

    @Test
    void aFinishedPartKeepsItsTempsWhenItIsNotPublishedBecauseItMayAlreadyBeRecordedAsPublishing() throws Exception {
        PartWriter writer = writer(1, BIG);
        writer.append(line(1), id(1));
        ClosedPart closed = writer.finish();
        writer.close();
        assertThat(storage.list("")).isEmpty();
        assertThat(Files.isRegularFile(file(closed.dataTempKey()))).isTrue();
        assertThat(Files.isRegularFile(file(closed.sidecarTempKey()))).isTrue();
        PartSettler.discardUnpublished(storage, closed);
        assertThat(leftovers()).isEmpty();
    }

    // ---- order of identities ---------------------------------------------------------------------------------------------

    @Test
    void textUuidAndObjectIdIdentitiesMustIncreaseStrictlyToo() throws Exception {
        UUID u1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID u2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
        org.bson.BsonObjectId o1 = new org.bson.BsonObjectId(new org.bson.types.ObjectId("507f1f77bcf86cd799439011"));
        org.bson.BsonObjectId o2 = new org.bson.BsonObjectId(new org.bson.types.ObjectId("507f1f77bcf86cd799439012"));
        RecordIdentity[][] ascending = {{RecordIdentity.ofPg("a"), RecordIdentity.ofPg("b")},
                {RecordIdentity.ofPg(u1), RecordIdentity.ofPg(u2)},
                {RecordIdentity.ofMongo(o1), RecordIdentity.ofMongo(o2)},
                {RecordIdentity.ofMongo(new org.bson.BsonString("x")), RecordIdentity.ofMongo(new org.bson.BsonString("y"))}};
        for (RecordIdentity[] pair : ascending) {
            try (PartWriter ok = writer(1, BIG)) {
                ok.append(line(1), pair[0]);
                ok.append(line(2), pair[1]);
                assertThat(ok.records()).isEqualTo(2);
            }
            for (RecordIdentity second : new RecordIdentity[] {pair[0], pair[0]}) { // a duplicate
                PartWriter dup = writer(1, BIG);
                dup.append(line(1), pair[0]);
                assertThatThrownBy(() -> dup.append(line(2), second)).isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("increas");
                assertThat(dup.isFailed()).isTrue();
                dup.close();
            }
            PartWriter back = writer(1, BIG);
            back.append(line(1), pair[1]);
            assertThatThrownBy(() -> back.append(line(2), pair[0])).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("increas");
            assertThat(back.isFailed()).isTrue();
            back.close();
        }
        assertThat(storage.list("")).isEmpty();
        assertThat(leftovers()).isEmpty();
    }

    @Test
    void identitiesOfDifferentTypesInOnePartAreRefused() throws Exception {
        PartWriter writer = writer(1, BIG);
        writer.append(line(1), RecordIdentity.ofPg(1L));
        assertThatThrownBy(() -> writer.append(line(2), RecordIdentity.ofPg("2"))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("type");
        assertThat(writer.isFailed()).isTrue();
        writer.close();
        assertThat(leftovers()).isEmpty();
    }

    @Test
    void theOrderIsCheckedAcrossPartsOfOneObjectToo() throws Exception {
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, new PartLimits(2, 1L << 40, 6));
        set.append(line(1), RecordIdentity.ofPg("b"));
        set.append(line(2), RecordIdentity.ofPg("c"));
        // the next record would start part 2, but its identity is not above the last one of part 1
        assertThatThrownBy(() -> set.append(line(3), RecordIdentity.ofPg("a"))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("increas");
        assertThat(set.isFailed()).isTrue();
        assertThat(set.published()).as("the full part was not rolled for a record that is refused").isEmpty();
        assertThat(storage.list("")).isEmpty();
        assertThat(leftovers()).isEmpty();
    }

    @Test
    void thePublishedSizeIsComparedWithTheRealFileAndAMismatchFailsThePart() throws Exception {
        for (String suffix : new String[] {"/part-000001.jsonl.zst", ".ids.jsonl.zst"}) {
            for (long delta : new long[] {1, -1}) {
                ArchiveLayout other = ArchiveLayout.of("local", 1, 11, null, 3, suffix.length() * 10 + (delta > 0 ? 1 : 2));
                HeadSizeStorage wrong = new HeadSizeStorage(storage, suffix, delta);
                PartWriter writer = new PartWriter(wrong, other, OBJECT, 1, BIG);
                writer.append(line(1), id(1));
                writer.finish();
                assertThatThrownBy(writer::publish).isInstanceOf(IOException.class).hasMessageContaining("size");
                assertThat(writer.isFailed()).isTrue();
                writer.close();
            }
        }
    }

    @Test
    void aMissingIdentityInAPartSetIsAClearRefusalToo() throws Exception {
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, BIG);
        assertThatThrownBy(() -> set.append(line(1), null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("identity");
        assertThat(set.isFailed()).isTrue();
    }

    @Test
    void aPublishedPartIsNeverOverwrittenAndTheFirstFileKeepsItsBytes() throws Exception {
        PartInfo first = writeParts(3).get(0);
        byte[] before = Files.readAllBytes(file(first.dataKey()));
        PartWriter again = writer(1, BIG);
        assertThatThrownBy(() -> again.append(line(9), id(9))).isInstanceOf(ArchiveKeyExistsException.class);
        assertThat(again.isFailed()).isTrue();
        again.close();
        assertThat(Files.readAllBytes(file(first.dataKey()))).isEqualTo(before);
        assertThat(leftovers()).isEmpty();
    }

    @Test
    void aTakenSidecarKeyFailsThePartAndRemovesTheDataTemp() throws Exception {
        storage.publish(layout.sidecarKey(OBJECT, 1), new byte[] {1});
        PartWriter writer = writer(1, BIG);
        assertThatThrownBy(() -> writer.append(line(1), id(1))).isInstanceOf(ArchiveKeyExistsException.class);
        writer.close();
        assertThat(storage.list("")).containsExactly(layout.sidecarKey(OBJECT, 1));
        assertThat(leftovers()).isEmpty();
    }

    private List<Path> leftovers() throws IOException {
        try (var walk = Files.walk(root)) {
            return walk.filter(p -> p.getFileName().toString().endsWith(".darp-tmp")).toList();
        }
    }

    // ---- streaming ------------------------------------------------------------------------------------------------

    @Test
    void aPartIsStreamedAndNeverHeldInMemory() throws Exception {
        // About 120 MB of incompressible lines: a writer that held the part (or its compressed bytes) would grow the heap by
        // about that much. The heap in use is measured after a full collection at several points.
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, BIG);
        byte[] noise = new byte[768];
        Random random = new Random(7);
        long baseline = usedHeap();
        long peak = 0;
        int records = 150_000;
        for (int i = 1; i <= records; i++) {
            random.nextBytes(noise);
            String text = java.util.Base64.getEncoder().encodeToString(noise);
            set.append("{\"id\":" + i + ",\"v\":\"" + text + "\"}", id(i));
            if (i % 25_000 == 0) {
                peak = Math.max(peak, usedHeap() - baseline);
            }
        }
        List<PartInfo> parts = set.finish();
        System.out.println("T09-STREAM: " + parts.get(0).uncompressedBytes() / 1_000_000 + " MB written, heap growth peak "
                + peak / 1_000_000 + " MB");
        assertThat(parts).hasSize(1);
        assertThat(parts.get(0).uncompressedBytes()).isGreaterThan(150_000L * 1000);
        assertThat(peak).as("heap growth while writing").isLessThan(48_000_000L);
        Files.delete(file(parts.get(0).dataKey()));
    }

    private static long usedHeap() {
        for (int i = 0; i < 3; i++) {
            System.gc();
        }
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    @Test
    void aLargePartIsStillExactlyOneFrame() throws Exception {
        PartSetWriter set = PartSetWriters.open(storage, layout, OBJECT, BIG);
        for (int i = 1; i <= 60_000; i++) {
            set.append(line(i), id(i));
        }
        PartInfo part = set.finish().get(0);
        byte[] bytes = Files.readAllBytes(file(part.dataKey()));
        assertThat(Zstd.findFrameCompressedSize(bytes)).isEqualTo(bytes.length);
        ArchiveCheck.sidecarMatchesData(file(part.dataKey()), file(part.sidecarKey()));
    }

    @Test
    void theZstdLevelIsUsed() throws Exception {
        Random random = new Random(3);
        PartSetWriter fast = PartSetWriters.open(storage, layout, OBJECT, new PartLimits(1_000_000, 1L << 40, 1));
        PartSetWriter slow = PartSetWriters.open(storage, ArchiveLayout.of("local", 1, 11, null, 3, 2), OBJECT,
                new PartLimits(1_000_000, 1L << 40, 19));
        for (int i = 1; i <= 20_000; i++) {
            String l = "{\"id\":" + i + ",\"v\":\"" + (random.nextInt(50)) + "-abcdefghij-" + random.nextInt(1000) + "\"}";
            fast.append(l, id(i));
            slow.append(l, id(i));
        }
        assertThat(slow.finish().get(0).dataBytes()).isLessThan(fast.finish().get(0).dataBytes());
    }

    // ---- limits -------------------------------------------------------------------------------------------------------

    @Test
    void theLimitsDefaultToTheTddValuesAndRefuseNonsense() {
        PartLimits defaults = PartLimits.defaults();
        assertThat(defaults.maxRecords()).isEqualTo(250_000);
        assertThat(defaults.maxBytes()).isEqualTo(512L * 1024 * 1024);
        assertThat(defaults.zstdLevel()).isEqualTo(6);
        assertThatThrownBy(() -> new PartLimits(0, 1, 6)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PartLimits(1, 0, 6)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PartLimits(1, 1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PartLimits(1, 1, 23)).isInstanceOf(IllegalArgumentException.class);
    }

    // ---- a storage that fails on demand ------------------------------------------------------------------------------

    /** Wraps the real storage; temps fail after {@code failAfterBytes}; publishing a sidecar fails when asked. */
    static final class FaultyStorage implements ArchiveStorage {
        private final ArchiveStorage real;
        private final long failAfterBytes;
        private final boolean failSidecarPublish;

        FaultyStorage(ArchiveStorage real, long failAfterBytes, boolean failSidecarPublish) {
            this.real = real;
            this.failAfterBytes = failAfterBytes;
            this.failSidecarPublish = failSidecarPublish;
        }

        @Override
        public TempObject openTempWrite(String key) throws IOException {
            TempObject temp = real.openTempWrite(key);
            return failAfterBytes == Long.MAX_VALUE ? temp : new FailingTemp(temp, failAfterBytes);
        }

        @Override
        public TempObject reopenTemp(String tempKey, String key) throws IOException {
            return real.reopenTemp(tempKey, key);
        }

        @Override
        public ObjectInfo publish(TempObject temp) throws IOException {
            if (failSidecarPublish && temp.key().endsWith(".ids.jsonl.zst")) {
                throw new IOException("injected publish failure");
            }
            return real.publish(temp instanceof FailingTemp failing ? failing.inner : temp);
        }

        @Override
        public InputStream open(String key) throws IOException {
            return real.open(key);
        }

        @Override
        public Optional<ObjectInfo> head(String key) throws IOException {
            return real.head(key);
        }

        @Override
        public boolean exists(String key) throws IOException {
            return real.exists(key);
        }

        @Override
        public List<String> list(String prefix) throws IOException {
            return real.list(prefix);
        }

        @Override
        public boolean deleteTemp(String tempKey) throws IOException {
            return real.deleteTemp(tempKey);
        }

        @Override
        public int deleteTemps(String prefix) throws IOException {
            return real.deleteTemps(prefix);
        }

        @Override
        public OptionalLong freeSpace() throws IOException {
            return real.freeSpace();
        }
    }

    static final class FailingTemp extends TempObject {
        final TempObject inner;
        private final long failAfter;
        private long written;

        FailingTemp(TempObject inner, long failAfter) {
            this.inner = inner;
            this.failAfter = failAfter;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            written += len;
            if (written > failAfter) {
                throw new IOException("injected write failure");
            }
            inner.write(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            inner.flush();
        }

        @Override
        public void close() throws IOException {
            inner.close();
        }

        @Override
        public String key() {
            return inner.key();
        }

        @Override
        public String tempKey() {
            return inner.tempKey();
        }

        @Override
        public long size() {
            return inner.size();
        }

        @Override
        public String sha256() {
            return inner.sha256();
        }

        @Override
        public boolean isClosed() {
            return inner.isClosed();
        }

        @Override
        public boolean isFailed() {
            return inner.isFailed();
        }
    }
}
