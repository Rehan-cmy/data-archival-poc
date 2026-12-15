package com.lifetrenz.darp.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CanonicalJsonTest {

    @Test
    void keyOrderDoesNotMatterButListOrderDoes() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("x", 1);
        a.put("y", List.of("p", "q"));
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("y", List.of("p", "q"));
        b.put("x", 1);
        Map<String, Object> c = Map.of("x", 1, "y", List.of("q", "p"));

        assertThat(CanonicalJson.of(a)).isEqualTo("{\"x\":1,\"y\":[\"p\",\"q\"]}").isEqualTo(CanonicalJson.of(b));
        assertThat(CanonicalJson.fingerprint(a)).isEqualTo(CanonicalJson.fingerprint(b))
                .isNotEqualTo(CanonicalJson.fingerprint(c));
    }

    @Test
    void fingerprintIsTheSha256OfTheCanonicalText() {
        // sha256 of the 2 bytes "{}" (worked value, not recomputed with the code under test)
        assertThat(CanonicalJson.fingerprint(Map.of()))
                .isEqualTo("44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a");
    }
}
