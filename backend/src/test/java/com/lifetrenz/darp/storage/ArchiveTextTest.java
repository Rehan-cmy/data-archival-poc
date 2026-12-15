package com.lifetrenz.darp.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class ArchiveTextTest {

    @Test
    void linesEndWithLineFeedOnlyAndCarryNoBom() {
        byte[] out = ArchiveText.lines(List.of("a", "b"));

        assertThat(out).isEqualTo(new byte[] {'a', '\n', 'b', '\n'});
    }

    @Test
    void arabicDevanagariAndEmojiSurviveAsUtf8() {
        String line = "\u0645\u0631\u062d\u0628\u0627 \u0928\u092e\u0938\u094d\u0924\u0947 \uD83D\uDE00";

        byte[] out = ArchiveText.lines(List.of(line));

        assertThat(new String(out, StandardCharsets.UTF_8)).isEqualTo(line + "\n");
        assertThat(ArchiveText.violations(out)).isEmpty();
    }

    @Test
    void aLineContainingCrOrLfIsRefused() {
        assertThatThrownBy(() -> ArchiveText.lines(List.of("a\r"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ArchiveText.lines(List.of("a\nb"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aFirstLineStartingWithABomIsRefused() {
        assertThatThrownBy(() -> ArchiveText.lines(List.of("\uFEFFx"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anUnpairedSurrogateIsRefusedInsteadOfBecomingAQuestionMark() {
        assertThatThrownBy(() -> ArchiveText.lines(List.of("bad\uD800"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void violationsNameABomACrInvalidUtf8AndAMissingFinalLineFeed() {
        assertThat(ArchiveText.violations(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'a', '\n'}))
                .anyMatch(v -> v.contains("BOM"));
        assertThat(ArchiveText.violations(new byte[] {'a', '\r', '\n'})).anyMatch(v -> v.contains("carriage return"));
        assertThat(ArchiveText.violations(new byte[] {(byte) 0xC3, '\n'})).anyMatch(v -> v.contains("UTF-8"));
        assertThat(ArchiveText.violations(new byte[] {'a'})).anyMatch(v -> v.contains("line feed"));
    }

    @Test
    void anEmptyFileHasNoViolations() {
        assertThat(ArchiveText.violations(new byte[0])).isEmpty();
    }

    @Test
    void requireValidThrowsWithTheViolations() {
        assertThatThrownBy(() -> ArchiveText.requireValid(new byte[] {'a', '\r', '\n'}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("carriage return");
    }
}
