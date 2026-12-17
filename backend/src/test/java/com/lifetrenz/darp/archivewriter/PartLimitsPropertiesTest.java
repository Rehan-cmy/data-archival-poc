package com.lifetrenz.darp.archivewriter;

import static org.assertj.core.api.Assertions.assertThat;

import com.lifetrenz.darp.registry.DarpProperties;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** darp.part.max-records, darp.part.max-bytes and darp.zstd.level (TDD 13): defaults and overrides, no Spring wiring. */
class PartLimitsPropertiesTest {

    @Test
    void withoutSettingsTheTddDefaultsApply() {
        DarpProperties properties = new Binder(new MapConfigurationPropertySource(Map.of()))
                .bindOrCreate("darp", DarpProperties.class);
        PartLimits limits = PartLimits.from(properties);
        assertThat(limits).isEqualTo(PartLimits.defaults());
        assertThat(limits.maxRecords()).isEqualTo(250_000);
        assertThat(limits.maxBytes()).isEqualTo(536_870_912L);
        assertThat(limits.zstdLevel()).isEqualTo(6);
    }

    @Test
    void theSettingsOverrideTheDefaults() {
        DarpProperties properties = new Binder(new MapConfigurationPropertySource(Map.of(
                "darp.part.max-records", "10", "darp.part.max-bytes", "2MB", "darp.zstd.level", "3")))
                .bindOrCreate("darp", DarpProperties.class);
        assertThat(PartLimits.from(properties)).isEqualTo(new PartLimits(10, 2L * 1024 * 1024, 3));
    }
}
