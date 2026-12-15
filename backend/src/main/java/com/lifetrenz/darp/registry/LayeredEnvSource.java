package com.lifetrenz.darp.registry;

import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** Process environment first, then the {@code .env} file. Blank values count as unset. */
public final class LayeredEnvSource implements EnvSource {

    private final Function<String, String> processEnv;
    private final Map<String, String> dotEnv;

    public LayeredEnvSource(Function<String, String> processEnv, Map<String, String> dotEnv) {
        this.processEnv = processEnv;
        this.dotEnv = dotEnv;
    }

    @Override
    public Optional<String> get(String name) {
        String value = processEnv.apply(name);
        if (value == null || value.isBlank()) {
            value = dotEnv.get(name);
        }
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(value);
    }
}
