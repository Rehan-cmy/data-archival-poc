package com.lifetrenz.darp.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lifetrenz.darp.archivewriter.ArchiveLayout;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Folder names (T08 decision 2, T09 fix round; needs confirmation from the plan author): a lower-case name of 18
 * characters or fewer is used as it is; anything else becomes the start of the lower-cased name, a separator and the 8 hex
 * digits of the SHA-256 of the full real name, 18 characters at most.
 */
class ObjectFolderNameTest {

    private static String hash(String realName) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(realName.getBytes(StandardCharsets.UTF_8))).substring(0, 8);
    }

    @ParameterizedTest
    @ValueSource(strings = {"activity_audit", "api_audit_log", "a.b-c=d", "x1", "customer_business", "return_order_item"})
    void aLowerCaseNameOf18CharactersOrFewerIsUsedAsItIs(String name) {
        assertThat(name.length()).isLessThanOrEqualTo(18);
        assertThat(ObjectFolderName.of(name)).isEqualTo(name);
    }

    @Test
    void theConstantsAre18And9And8() {
        assertThat(ObjectFolderName.MAX_LENGTH).isEqualTo(18);
        assertThat(ObjectFolderName.HASH_LENGTH).isEqualTo(8);
        assertThat(ObjectFolderName.SEPARATOR).isEqualTo("-");
    }

    @Test
    void aNameOf18CharactersStaysAndOneOf19IsShortened() throws Exception {
        String eighteen = "abcdefghijklmnopqr";
        String nineteen = "abcdefghijklmnopqrs";
        assertThat(ObjectFolderName.of(eighteen)).isEqualTo(eighteen);
        assertThat(ObjectFolderName.of(nineteen)).isEqualTo("abcdefghi-" + hash(nineteen)).hasSize(18);
    }

    @Test
    void theTwoLongFixtureAndSpecNamesGetTheStartPlusTheHashOfTheFullName() throws Exception {
        assertThat(ObjectFolderName.of("discount_item_transaction")).isEqualTo("discount_-" + hash("discount_item_transaction"));
        assertThat(ObjectFolderName.of("prescription_order_event_item"))
                .isEqualTo("prescript-" + hash("prescription_order_event_item"));
        assertThat(ObjectFolderName.of("activity_audit_change")).isEqualTo("activity_-" + hash("activity_audit_change"));
        for (String name : List.of("discount_item_transaction", "prescription_order_event_item")) {
            assertThat(ObjectFolderName.of(name)).hasSize(18);
        }
    }

    @Test
    void aSixtyThreeCharacterNameIsShortenedToo() throws Exception {
        String name = ("table_with_a_very_long_name_").repeat(3).substring(0, 63);
        assertThat(name).hasSize(63);
        String folder = ObjectFolderName.of(name);
        assertThat(folder).isEqualTo("table_wit-" + hash(name)).hasSize(18);
    }

    @Test
    void aNameWithCapitalsIsLowerCasedWithTheHashAndShortenedIfItWouldGoOver18() throws Exception {
        assertThat(ObjectFolderName.of("Orders")).isEqualTo("orders-" + hash("Orders")); // 15
        assertThat(ObjectFolderName.of("ABCDEFGHI")).isEqualTo("abcdefghi-" + hash("ABCDEFGHI")).hasSize(18);
        assertThat(ObjectFolderName.of("ABCDEFGHIJ")).isEqualTo("abcdefghi-" + hash("ABCDEFGHIJ")).hasSize(18);
        assertThat(ObjectFolderName.of("CustomerBusinessSite")).isEqualTo("customerb-" + hash("CustomerBusinessSite"));
        assertThat(ObjectFolderName.of("PatientForm")).isEqualTo("patientfo-" + hash("PatientForm"));
    }

    @Test
    void namesThatDifferOnlyInCaseNeverShareAFolderAndTheResultIsStable() {
        assertThat(ObjectFolderName.of("Orders")).isNotEqualTo(ObjectFolderName.of("orders"));
        assertThat(ObjectFolderName.of("Orders")).isNotEqualTo(ObjectFolderName.of("ORDERS"));
        assertThat(ObjectFolderName.of("Orders")).isEqualTo(ObjectFolderName.of("Orders"));
        assertThat(ObjectFolderName.of("Orders")).startsWith("orders-");
    }

    @Test
    void namesWithTheSameBeginningGetDifferentFoldersBecauseTheHashCoversTheFullName() throws Exception {
        String a = "customer_business_site";
        String b = "customer_business_sites";
        String c = "customer_business_site2";
        assertThat(ObjectFolderName.of(a)).startsWith("customer_-");
        assertThat(ObjectFolderName.of(b)).startsWith("customer_-");
        assertThat(ObjectFolderName.of(c)).startsWith("customer_-");
        assertThat(List.of(ObjectFolderName.of(a), ObjectFolderName.of(b), ObjectFolderName.of(c))).doesNotHaveDuplicates();
        assertThat(ObjectFolderName.of(a)).endsWith(hash(a));
        // a name that differs from another only after the 18th character
        assertThat(ObjectFolderName.of("abcdefghijklmnopqrX".toLowerCase()))
                .isNotEqualTo(ObjectFolderName.of("abcdefghijklmnopqrY".toLowerCase()));
    }

    @Test
    void theFolderDependsOnTheObjectNameOnly() {
        assertThat(ObjectFolderName.of("discount_item_transaction")).isEqualTo(ObjectFolderName.of("discount_item_transaction"));
    }

    @Test
    void theFolderNameIsAValidKeySegment() {
        for (String name : new String[] {"Orders", "orders", "MixedCase_Name.v2", "discount_item_transaction"}) {
            assertThat(ArchiveKeys.segments("data/" + ObjectFolderName.of(name) + "/part-000001.jsonl.zst")).hasSize(3);
        }
    }

    @Test
    void aCapitalisedReservedWindowsNameIsSafeBecauseTheHashIsAppended() {
        assertThat(ObjectFolderName.of("Con")).startsWith("con-").hasSize(3 + 1 + ObjectFolderName.HASH_LENGTH);
    }

    @ParameterizedTest
    @ValueSource(strings = {"has space", "name$x", "café", "a/b", "nul", "",
            "abcdefghijklmnopqrstuvw$x", "abcdefghijklmnopqrstuvw x", "abcdefghijklmnopqrstuvwé"})
    void aNameThatCannotBeAFolderIsRefusedWithAClearMessageNeverChangedSilently(String name) {
        assertThatThrownBy(() -> ObjectFolderName.of(name)).isInstanceOf(InvalidArchiveKeyException.class);
    }

    @Test
    void theLongestKeyWithShortFoldersFitsTheLimitOf120EvenWithSixDigitIdsAndEightCharacterEnvironment() {
        ArchiveLayout layout = ArchiveLayout.of("envcode8", 123456, 123456, 123456L, 123456, 123456);
        for (String name : new String[] {"discount_item_transaction", "prescription_order_event_item",
                "a_name_of_sixty_three_characters_______________________________"}) {
            assertThat(layout.sidecarKey(ObjectFolderName.of(name), 1).length()).isLessThanOrEqualTo(120);
        }
    }

    // ---- two objects in one archive must not share a folder ------------------------------------------------------------

    @Test
    void foldersForGivesEveryNameItsFolderOrRefusesTheWholeSetBeforeAnythingIsWritten() {
        var folders = ObjectFolderName.foldersFor(List.of("activity_audit", "activity_audit_change", "Orders"));
        assertThat(folders).containsExactly(
                java.util.Map.entry("activity_audit", "activity_audit"),
                java.util.Map.entry("activity_audit_change", ObjectFolderName.of("activity_audit_change")),
                java.util.Map.entry("Orders", ObjectFolderName.of("Orders")));
        assertThatThrownBy(() -> ObjectFolderName.foldersFor(List.of("a", "b", "a"))).isInstanceOf(InvalidArchiveKeyException.class);
        assertThatThrownBy(() -> ObjectFolderName.foldersFor(List.of("a", "has space"))).isInstanceOf(InvalidArchiveKeyException.class);
        assertThatThrownBy(() -> ObjectFolderName.foldersFor(java.util.Arrays.asList("a", null))).isInstanceOf(InvalidArchiveKeyException.class);
    }

    @Test
    void twoObjectsWithTheSameFolderAreRefused() {
        assertThatThrownBy(() -> ObjectFolderName.requireDistinct(List.of("alpha", "beta"), name -> "same"))
                .isInstanceOf(InvalidArchiveKeyException.class).hasMessageContaining("same");
        assertThatThrownBy(() -> ObjectFolderName.requireDistinct(List.of("orders", "orders")))
                .isInstanceOf(InvalidArchiveKeyException.class);
        ObjectFolderName.requireDistinct(List.of("Orders", "orders", "ORDERS", "discount_item_transaction"));
    }
}
