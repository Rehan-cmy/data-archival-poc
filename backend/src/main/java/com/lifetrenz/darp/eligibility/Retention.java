package com.lifetrenz.darp.eligibility;

/** Keep records for {@code amount} calendar days, months or years. */
public record Retention(int amount, Unit unit) {
    public enum Unit { DAYS, MONTHS, YEARS }
}
