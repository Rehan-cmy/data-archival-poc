package com.lifetrenz.darp.archivewriter;

import com.lifetrenz.darp.storage.ObjectInfo;

/** The two files that close an execution's data: the manifest and the checksums file that covers it. */
public record ManifestFiles(ObjectInfo manifest, ObjectInfo checksums) {
}
