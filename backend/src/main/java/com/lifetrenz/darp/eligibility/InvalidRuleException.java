package com.lifetrenz.darp.eligibility;

import java.util.List;

/** Every problem found in a rule, in one error. Messages name fields and types, never values. */
public class InvalidRuleException extends IllegalArgumentException {
    private final List<String> problems;

    public InvalidRuleException(List<String> problems) {
        super("invalid eligibility rule: " + String.join("; ", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }
}
