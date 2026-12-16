package com.lifetrenz.darp.eligibility;

/** The object's own field names for the customer, business and site that own a record (null: the object has none). */
public record Ownership(String customerField, String businessField, String siteField) {
}
