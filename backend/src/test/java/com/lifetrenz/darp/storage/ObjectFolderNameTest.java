package com.lifetrenz.darp.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** T08 decision 2: lower-case names as they are; names with capitals lower-cased plus a short hash. */
class ObjectFolderNameTest {

    @ParameterizedTest
    @ValueSource(strings = {"activity_audit", "api_audit_log", "a.b-c=d", "x1"})
    void aLowerCaseNameIsUsedAsItIs(String name) {
        assertThat(ObjectFolderName.of(name)).isEqualTo(name);
    }

    @Test
    void aNameWithCapitalsBecomesTheLowerCasedNamePlusTheShortHashOfTheRealName() throws Exception {
        String expectedHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest("PatientForm".getBytes(StandardCharsets.UTF_8))).substring(0, ObjectFolderName.HASH_LENGTH);

        String folder = ObjectFolderName.of("PatientForm");

        assertThat(folder).isEqualTo("patientform" + ObjectFolderName.SEPARATOR + expectedHash);
        assertThat(ObjectFolderName.HASH_LENGTH).isEqualTo(8);
    }

    @Test
    void namesThatDifferOnlyInCaseNeverShareAFolderAndTheResultIsStable() {
        assertThat(ObjectFolderName.of("Orders")).isNotEqualTo(ObjectFolderName.of("orders"));
        assertThat(ObjectFolderName.of("Orders")).isNotEqualTo(ObjectFolderName.of("ORDERS"));
        assertThat(ObjectFolderName.of("Orders")).isEqualTo(ObjectFolderName.of("Orders"));
        assertThat(ObjectFolderName.of("Orders")).startsWith("orders-");
    }

    @Test
    void theFolderNameIsAValidKeySegment() {
        for (String name : new String[] {"Orders", "orders", "MixedCase_Name.v2"}) {
            assertThat(ArchiveKeys.segments("data/" + ObjectFolderName.of(name) + "/part-000001.jsonl.zst")).hasSize(3);
        }
    }

    @Test
    void aCapitalisedReservedWindowsNameIsSafeBecauseTheHashIsAppended() {
        assertThat(ObjectFolderName.of("Con")).startsWith("con-").hasSize(3 + 1 + ObjectFolderName.HASH_LENGTH);
    }

    @ParameterizedTest
    @ValueSource(strings = {"has space", "name$x", "café", "a/b", "nul", ""})
    void aNameThatCannotBeAFolderIsRefusedWithAClearMessageNeverChangedSilently(String name) {
        assertThatThrownBy(() -> ObjectFolderName.of(name)).isInstanceOf(InvalidArchiveKeyException.class);
    }
}
