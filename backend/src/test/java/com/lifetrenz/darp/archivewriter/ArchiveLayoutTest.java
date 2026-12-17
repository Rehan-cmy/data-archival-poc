package com.lifetrenz.darp.archivewriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lifetrenz.darp.storage.InvalidArchiveKeyException;
import org.junit.jupiter.api.Test;

/** The key builder (plan T09: layout env=/cust=/biz=/site=/obj=/exec=; TDD 7.1; keys hold codes and ids only). */
class ArchiveLayoutTest {

    @Test
    void theKeyFollowsTheOrderEnvCustBizSiteObjExec() {
        ArchiveLayout layout = ArchiveLayout.of("local", 1, 11, 112L, 3, 123);
        assertThat(layout.prefix()).isEqualTo("env=local/cust=1/biz=11/site=112/obj=3/exec=000123");
        assertThat(layout.manifestKey()).isEqualTo(layout.prefix() + "/manifest.json");
        assertThat(layout.checksumsKey()).isEqualTo(layout.prefix() + "/checksums.sha256");
        assertThat(layout.finalizedKey()).isEqualTo(layout.prefix() + "/_FINALIZED");
    }

    @Test
    void aMissingSiteIsTheExactTokenSiteAllInUpperCase() {
        assertThat(ArchiveLayout.of("local", 1, 11, null, 3, 1).prefix())
                .isEqualTo("env=local/cust=1/biz=11/site=ALL/obj=3/exec=000001");
    }

    @Test
    void execAndPartAreFilledWithZerosToSixDigitsAndNeverCutWhenWider() {
        assertThat(ArchiveLayout.of("local", 1, 11, null, 3, 7).prefix()).endsWith("/exec=000007");
        assertThat(ArchiveLayout.of("local", 1, 11, null, 3, 1234567).prefix()).endsWith("/exec=1234567");
        ArchiveLayout layout = ArchiveLayout.of("local", 1, 11, null, 3, 7);
        assertThat(layout.dataPartRelative("activity_audit", 1)).isEqualTo("data/activity_audit/part-000001.jsonl.zst");
        assertThat(layout.sidecarRelative("activity_audit", 1))
                .isEqualTo("data/activity_audit/part-000001.ids.jsonl.zst");
        assertThat(layout.dataPartRelative("activity_audit", 1234567))
                .isEqualTo("data/activity_audit/part-1234567.jsonl.zst");
        assertThat(layout.dataPartKey("activity_audit", 12)).isEqualTo(layout.prefix()
                + "/data/activity_audit/part-000012.jsonl.zst");
        assertThat(layout.sidecarKey("activity_audit", 12)).isEqualTo(layout.prefix()
                + "/data/activity_audit/part-000012.ids.jsonl.zst");
    }

    @Test
    void anObjectNameWithCapitalsUsesTheT08FolderNameInTheKey() {
        ArchiveLayout layout = ArchiveLayout.of("local", 1, 11, null, 3, 7);
        String folder = com.lifetrenz.darp.storage.ObjectFolderName.of("Orders");
        assertThat(folder).isNotEqualTo("Orders").startsWith("orders-");
        assertThat(layout.dataPartRelative(folder, 1)).startsWith("data/" + folder + "/");
        assertThatThrownBy(() -> layout.dataPartRelative("Orders", 1)).isInstanceOf(InvalidArchiveKeyException.class);
    }

    @Test
    void relativeStripsTheExecutionPrefixAndRefusesAForeignKey() {
        ArchiveLayout layout = ArchiveLayout.of("local", 1, 11, null, 3, 7);
        assertThat(layout.relative(layout.dataPartKey("t", 1))).isEqualTo("data/t/part-000001.jsonl.zst");
        assertThat(layout.relative(layout.manifestKey())).isEqualTo("manifest.json");
        assertThatThrownBy(() -> layout.relative("env=local/cust=1/biz=11/site=ALL/obj=3/exec=000008/manifest.json"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theLongestKeyOfTheFixtureObjectsFitsTheLimitOf120() {
        // Fixture ids: customer 1, businesses 11 and 21, sites up to 3 digits, objects 1 to 4, six-digit exec.
        int longest = 0;
        for (String object : new String[] {"activity_audit", "activity_audit_change", "api_audit_log",
                "discount_item_transaction"}) {
            ArchiveLayout layout = ArchiveLayout.of("local", 1, 21, 112L, 4, 999999);
            longest = Math.max(longest, layout.sidecarKey(object, 999999).length());
            longest = Math.max(longest, layout.dataPartKey(object, 999999).length());
        }
        System.out.println("T09-LAYOUT: longest fixture key is " + longest + " of 120 characters");
        assertThat(longest).isLessThanOrEqualTo(120);
    }

    @Test
    void aKeyOverTheLimitIsRefusedWithTheLengthAndNeverCutShort() {
        // Six-digit core ids, an eight-character environment code and the longest object name: 127 characters.
        ArchiveLayout layout = ArchiveLayout.of("envcode8", 123456, 123456, 123456L, 123456, 123456);
        assertThatThrownBy(() -> layout.sidecarKey("discount_item_transaction", 1))
                .isInstanceOf(InvalidArchiveKeyException.class)
                .hasMessageContaining("120");
        // the same layout works for a shorter object name: nothing was changed silently
        assertThat(layout.dataPartKey("api_audit_log", 1)).hasSizeLessThanOrEqualTo(120);
    }

    @Test
    void anEnvironmentCodeWithCapitalsOrOddCharactersIsRefused() {
        assertThatThrownBy(() -> ArchiveLayout.of("Local", 1, 1, null, 1, 1)).isInstanceOf(InvalidArchiveKeyException.class);
        assertThatThrownBy(() -> ArchiveLayout.of("lo/cal", 1, 1, null, 1, 1)).isInstanceOf(InvalidArchiveKeyException.class);
        assertThatThrownBy(() -> ArchiveLayout.of("", 1, 1, null, 1, 1)).isInstanceOf(InvalidArchiveKeyException.class);
        assertThatThrownBy(() -> ArchiveLayout.of(null, 1, 1, null, 1, 1)).isInstanceOf(InvalidArchiveKeyException.class);
    }

    @Test
    void idsBelowOneAndPartNumbersBelowOneAreRefused() {
        assertThatThrownBy(() -> ArchiveLayout.of("local", 0, 1, null, 1, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArchiveLayout.of("local", 1, -1, null, 1, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArchiveLayout.of("local", 1, 1, 0L, 1, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArchiveLayout.of("local", 1, 1, null, 0, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArchiveLayout.of("local", 1, 1, null, 1, 0)).isInstanceOf(IllegalArgumentException.class);
        ArchiveLayout layout = ArchiveLayout.of("local", 1, 1, null, 1, 1);
        assertThatThrownBy(() -> layout.dataPartKey("t", 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theKeyHoldsCodesAndIdsOnlyNoNames() {
        String key = ArchiveLayout.of("local", 3, 7, 112L, 2, 5).sidecarKey("activity_audit", 1);
        assertThat(key).matches("env=[a-z0-9._-]+/cust=\\d+/biz=\\d+/site=(\\d+|ALL)/obj=\\d+/exec=\\d{6,}/data/[a-z0-9._-]+/part-\\d{6,}\\.ids\\.jsonl\\.zst");
    }
}
