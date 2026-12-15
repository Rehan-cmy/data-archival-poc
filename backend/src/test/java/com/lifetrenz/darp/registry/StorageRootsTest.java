package com.lifetrenz.darp.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StorageRootsTest {

    @TempDir
    Path base;

    @Test
    void createsAMissingRelativeRootAndLeavesNoProbeFile() throws Exception {
        Path root = StorageRoots.prepare(base, "local-default", "./data/archive");
        assertThat(root).isEqualTo(base.resolve("data/archive").toAbsolutePath().normalize());
        assertThat(Files.isDirectory(root)).isTrue();
        try (var files = Files.list(root)) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void rejectsARootThatIsAFile() throws Exception {
        Path file = Files.writeString(base.resolve("not-a-dir"), "x");
        assertThatThrownBy(() -> StorageRoots.prepare(base, "bad", file.toString()))
                .isInstanceOf(ConnectionsConfigException.class)
                .hasMessageContaining("Storage location 'bad'");
    }

    @Test
    void resolveDoesNotTouchTheDisk() {
        Path p = StorageRoots.resolve(base, "./nope/x");
        assertThat(p).isEqualTo(base.resolve("nope/x").toAbsolutePath().normalize());
        assertThat(Files.exists(p)).isFalse();
    }
}
