package com.lifetrenz.darp.registry;

/** Seam: probes one database type (reachability, version, replica set, write privileges). */
public interface ConnectionTester {

    DatabaseType type();

    ConnectionTestResult test(ResolvedConnection connection);
}
