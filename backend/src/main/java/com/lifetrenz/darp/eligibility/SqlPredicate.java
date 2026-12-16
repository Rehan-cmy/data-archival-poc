package com.lifetrenz.darp.eligibility;

import java.util.List;

/** A WHERE fragment with {@code ?} placeholders only; every value is in {@code params}, in order. */
public record SqlPredicate(String sql, List<Object> params) {
}
