package com.lifetrenz.darp.eligibility;

/** Which owner(s) a rule covers. A null value means "not constrained". */
public record Scope(Long customerId, Long businessId, Long siteId) {
}
