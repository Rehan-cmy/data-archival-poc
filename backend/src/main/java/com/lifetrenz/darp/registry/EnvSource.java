package com.lifetrenz.darp.registry;

import java.util.Optional;

/** Where {@code ${VAR}} placeholders and the metadata password come from (seam: environment). */
public interface EnvSource {

    /** The value, or empty when the variable is unset or blank. */
    Optional<String> get(String name);
}
