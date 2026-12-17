package com.lifetrenz.darp.archivewriter;

import com.lifetrenz.darp.storage.ArchiveKeys;
import com.lifetrenz.darp.storage.InvalidArchiveKeyException;
import java.util.Locale;

/**
 * The keys of one execution (TDD 7.1, plan T09): {@code env=/cust=/biz=/site=/obj=/exec=}, then the files. Codes and ids
 * only, never names. {@code exec} and the part number are filled with zeros to at least six digits and never cut. A key
 * that breaks the key rules, including the limit of 120 characters, is refused with the reason, never shortened.
 */
public final class ArchiveLayout {

    public static final String MANIFEST = "manifest.json";
    public static final String CHECKSUMS = "checksums.sha256";
    public static final String FINALIZED = "_FINALIZED";

    private final String prefix;
    private final String executionFolderId;

    private ArchiveLayout(String prefix, String executionFolderId) {
        this.prefix = prefix;
        this.executionFolderId = executionFolderId;
    }

    /**
     * @param environmentCode the lower-case environment code
     * @param siteCoreId the site, or null for all sites (written as the exact token {@code ALL})
     */
    public static ArchiveLayout of(String environmentCode, long customerCoreId, long businessCoreId, Long siteCoreId,
            long dataObjectId, long executionId) {
        if (environmentCode == null || environmentCode.isEmpty() || environmentCode.indexOf('/') >= 0) {
            throw new InvalidArchiveKeyException("The environment code is empty or contains '/'");
        }
        requirePositive(customerCoreId, "customer");
        requirePositive(businessCoreId, "business");
        if (siteCoreId != null) {
            requirePositive(siteCoreId, "site");
        }
        requirePositive(dataObjectId, "data object");
        requirePositive(executionId, "execution");
        String site = siteCoreId == null ? "ALL" : Long.toString(siteCoreId);
        String prefix = "env=" + environmentCode + "/cust=" + customerCoreId + "/biz=" + businessCoreId + "/site=" + site
                + "/obj=" + dataObjectId + "/exec=" + pad(executionId);
        ArchiveKeys.segments(prefix + "/" + MANIFEST);
        return new ArchiveLayout(prefix, pad(executionId));
    }

    private static void requirePositive(long id, String what) {
        if (id < 1) {
            throw new IllegalArgumentException("The " + what + " id must be at least 1");
        }
    }

    /** At least six digits; a wider number is kept whole. */
    static String pad(long number) {
        String text = Long.toString(number);
        return text.length() >= 6 ? text : "0".repeat(6 - text.length()) + text;
    }

    /** The text after {@code exec=}; the manifest's {@code executionId} must be exactly this. */
    public String executionFolderId() {
        return executionFolderId;
    }

    /** The folder of the execution, for example {@code env=local/cust=1/biz=11/site=ALL/obj=3/exec=000123}. */
    public String prefix() {
        return prefix;
    }

    public String manifestKey() {
        return key(MANIFEST);
    }

    public String checksumsKey() {
        return key(CHECKSUMS);
    }

    public String finalizedKey() {
        return key(FINALIZED);
    }

    public String dataPartRelative(String objectFolder, int partNo) {
        return partRelative(objectFolder, partNo, ".jsonl.zst");
    }

    public String sidecarRelative(String objectFolder, int partNo) {
        return partRelative(objectFolder, partNo, ".ids.jsonl.zst");
    }

    public String dataPartKey(String objectFolder, int partNo) {
        return prefix + "/" + dataPartRelative(objectFolder, partNo);
    }

    public String sidecarKey(String objectFolder, int partNo) {
        return prefix + "/" + sidecarRelative(objectFolder, partNo);
    }

    /** The key of a file of this execution, validated against the key rules. */
    public String key(String relative) {
        String key = prefix + "/" + relative;
        ArchiveKeys.segments(key);
        return key;
    }

    /** The path of a key of this execution relative to the execution folder (the form used in the manifest). */
    public String relative(String key) {
        String start = prefix + "/";
        if (key == null || !key.startsWith(start)) {
            throw new IllegalArgumentException("The key does not belong to this execution");
        }
        return key.substring(start.length());
    }

    private String partRelative(String objectFolder, int partNo, String suffix) {
        if (partNo < 1) {
            throw new IllegalArgumentException("The part number must be at least 1");
        }
        if (objectFolder == null || objectFolder.isEmpty() || objectFolder.indexOf('/') >= 0) {
            throw new InvalidArchiveKeyException("The object folder name is empty or contains '/'");
        }
        String relative = "data/" + objectFolder + "/part-" + pad(partNo) + suffix;
        key(relative);
        return relative;
    }

    @Override
    public String toString() {
        return "ArchiveLayout[" + prefix.toLowerCase(Locale.ROOT) + "]";
    }
}
