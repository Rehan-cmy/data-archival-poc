package com.lifetrenz.darp.storage;

/** A published object: its key, size in bytes and SHA-256 (lower-case hex) over the exact stored bytes. */
public record ObjectInfo(String key, long size, String sha256) {
}
