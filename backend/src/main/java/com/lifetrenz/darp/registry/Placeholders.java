package com.lifetrenz.darp.registry;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** {@code ${VAR}} substitution against an {@link EnvSource}. */
public final class Placeholders {

    private static final Pattern VAR = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");

    private Placeholders() {
    }

    public static List<String> names(String template) {
        List<String> names = new ArrayList<>();
        if (template != null) {
            Matcher m = VAR.matcher(template);
            while (m.find()) {
                names.add(m.group(1));
            }
        }
        return names;
    }

    /** Replaces every placeholder; throws {@link MissingVariableException} naming the first missing variable. */
    public static String resolve(String template, EnvSource env) {
        if (template == null) {
            return null;
        }
        Matcher m = VAR.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = env.get(m.group(1)).orElseThrow(() -> new MissingVariableException(m.group(1)));
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        m.appendTail(out);
        return out.toString();
    }

    public static class MissingVariableException extends RuntimeException {
        private final String variable;

        public MissingVariableException(String variable) {
            super("environment variable " + variable + " is not set");
            this.variable = variable;
        }

        public String variable() {
            return variable;
        }
    }
}
