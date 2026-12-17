package com.lifetrenz.darp.archivewriter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lifetrenz.darp.archiveformat.CanonicalFormat;
import com.lifetrenz.darp.storage.ObjectFolderName;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Builds {@code manifest.json} (TDD 7.6, format version 1): UTF-8, no BOM, LF only, ends with a line feed. The manifest
 * holds counts, keys, hashes and ids, never record content, and never a credential or connection string.
 */
public final class ManifestBuilder {

    public static final int FORMAT_VERSION = 1;
    /** Manifest value for MongoDB documents (the TDD names the PostgreSQL convention only; an assumption). */
    public static final String MONGO_CONVENTION = "mongo-canonical-extended-json-v2";

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));
    private static final Pattern SECRET_LIKE = Pattern.compile("(?i)(^|[^a-z])(password|passwd|pwd|secret|token)\\s*[=:]");

    private ManifestBuilder() {
    }

    public static byte[] build(ManifestData data) {
        validate(data);
        ObjectNode root = MAPPER.createObjectNode();
        root.put("formatVersion", FORMAT_VERSION);
        root.put("executionId", data.executionId());
        root.put("createdAt", DateTimeFormatter.ISO_INSTANT.format(data.createdAt().truncatedTo(ChronoUnit.SECONDS)));
        root.putObject("environment").put("code", data.environmentCode());

        ObjectNode scope = root.putObject("scope");
        party(scope.putObject("customer"), data.scope().customer());
        party(scope.putObject("business"), data.scope().business());
        ObjectNode site = scope.putObject("site");
        site.put("mode", data.scope().site().mode());
        if (data.scope().site().coreId() != null) {
            site.put("coreId", data.scope().site().coreId());
        }
        ArrayNode regions = scope.putArray("regionIds");
        data.scope().regionIds().forEach(regions::add);

        ObjectNode source = root.putObject("source");
        ManifestData.Source s = data.source();
        source.put("service", s.service());
        source.put("dbType", s.dbType());
        source.put("database", s.database());
        source.put("object", s.object());
        source.put("identity", s.identity());
        source.put("schemaFingerprint", s.schemaFingerprint());

        ObjectNode config = root.putObject("config");
        ManifestData.Config c = data.config();
        config.put("configId", c.configId());
        config.put("version", c.version());
        config.put("dateField", c.dateField());
        if (c.windowLower() == null) {
            config.putNull("windowLower");
        } else {
            config.put("windowLower", DateTimeFormatter.ISO_INSTANT.format(c.windowLower()));
        }
        config.put("cutoff", DateTimeFormatter.ISO_INSTANT.format(c.cutoff()));
        config.put("cutoffTimeZone", c.cutoffTimeZone());
        config.set("conditions", conditions(c.conditionsJson()));

        ObjectNode serialization = root.putObject("serialization");
        serialization.put("format", "JSONL");
        serialization.put("compression", "zstd");
        serialization.put("typeConvention", "POSTGRESQL".equals(s.dbType()) ? CanonicalFormat.PG_CONVENTION
                : MONGO_CONVENTION);
        serialization.put("hash", CanonicalFormat.HASH_RULE);

        ArrayNode objects = root.putArray("objects");
        for (ManifestData.ObjectEntry entry : data.objects()) {
            ObjectNode object = objects.addObject();
            object.put("name", entry.name());
            object.put("folder", ObjectFolderName.of(entry.name()));
            object.put("role", entry.role());
            if ("CHILD".equals(entry.role())) {
                object.put("parent", entry.parent());
                object.put("fk", entry.fk());
            }
            object.put("recordCount", entry.parts().stream().mapToLong(PartInfo::records).sum());
            ArrayNode parts = object.putArray("parts");
            for (PartInfo part : entry.parts()) {
                ObjectNode p = parts.addObject();
                p.put("no", part.partNo());
                p.put("key", part.dataRelativeKey());
                p.put("records", part.records());
                p.put("bytes", part.dataBytes());
                p.put("sha256", part.dataSha256());
                p.put("firstId", part.firstId().displayText());
                p.put("lastId", part.lastId().displayText());
                ObjectNode sidecar = p.putObject("sidecar");
                sidecar.put("key", part.sidecarRelativeKey());
                sidecar.put("bytes", part.sidecarBytes());
                sidecar.put("sha256", part.sidecarSha256());
            }
        }

        ObjectNode counts = root.putObject("counts");
        counts.put("eligible", data.counts().eligible());
        counts.put("extracted", data.counts().extracted());
        counts.put("unresolvedScopeExcluded", data.counts().unresolvedScopeExcluded());
        ObjectNode tool = root.putObject("tool");
        tool.put("name", data.tool().name());
        tool.put("version", data.tool().version());
        return write(root);
    }

    private static void party(ObjectNode node, ManifestData.Party party) {
        node.put("coreId", party.coreId());
        node.put("name", party.name());
    }

    private static JsonNode conditions(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("The conditions are not valid JSON");
        }
    }

    /** LF line ends whatever the platform (Jackson's default indenter would use the system line separator). */
    private static byte[] write(ObjectNode root) {
        DefaultPrettyPrinter printer = new DefaultPrettyPrinter();
        DefaultIndenter indenter = new DefaultIndenter("  ", "\n");
        printer.indentObjectsWith(indenter);
        printer.indentArraysWith(indenter);
        try {
            String text = MAPPER.writer(printer).writeValueAsString(root) + "\n";
            return text.getBytes(StandardCharsets.UTF_8);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("The manifest could not be written", e);
        }
    }

    private static void validate(ManifestData d) {
        Missing.check(d, "manifest data");
        Missing.check(d.scope(), "scope");
        Missing.check(d.source(), "source");
        Missing.check(d.config(), "config");
        Missing.check(d.counts(), "counts");
        Missing.check(d.tool(), "tool");
        Missing.check(d.objects(), "objects");
        Missing.check(d.createdAt(), "createdAt");
        Missing.check(d.scope().customer(), "scope.customer");
        Missing.check(d.scope().business(), "scope.business");
        Missing.check(d.scope().site(), "scope.site");
        Missing.check(d.scope().regionIds(), "scope.regionIds");
        Missing.check(d.config().cutoff(), "config.cutoff");
        Missing.check(d.config().conditionsJson(), "config.conditions");
        if (d.objects().isEmpty()) {
            throw new IllegalArgumentException("The manifest needs at least one object");
        }
        for (ManifestData.ObjectEntry entry : d.objects()) {
            Missing.check(entry, "object");
            Missing.check(entry.name(), "object name");
            Missing.check(entry.role(), "object role");
            Missing.check(entry.parts(), "object parts");
            for (PartInfo part : entry.parts()) {
                Missing.check(part, "part");
            }
        }
        for (String text : new String[] {d.executionId(), d.environmentCode(), d.scope().customer().name(),
                d.scope().business().name(), d.source().service(), d.source().dbType(), d.source().database(),
                d.source().object(), d.source().identity(), d.source().schemaFingerprint(), d.config().configId(),
                d.config().dateField(), d.config().cutoffTimeZone(), d.tool().name(), d.tool().version()}) {
            requireText(text);
        }
        if (!"POSTGRESQL".equals(d.source().dbType()) && !"MONGODB".equals(d.source().dbType())) {
            throw new IllegalArgumentException("dbType must be POSTGRESQL or MONGODB");
        }
        if (!"ALL_INCLUDING_UNASSIGNED".equals(d.scope().site().mode()) && !"SPECIFIC".equals(d.scope().site().mode())) {
            throw new IllegalArgumentException("Unknown site mode");
        }
        conditions(d.config().conditionsJson());

        ObjectFolderName.requireDistinct(d.objects().stream().map(ManifestData.ObjectEntry::name).toList());
        Set<String> names = new HashSet<>();
        Set<String> keys = new HashSet<>();
        int mains = 0;
        for (ManifestData.ObjectEntry entry : d.objects()) {
            requireText(entry.name());
            if (!names.add(entry.name())) {
                throw new IllegalArgumentException("Two objects have the same name");
            }
            if ("MAIN".equals(entry.role())) {
                mains++;
                if (entry.parent() != null || entry.fk() != null) {
                    throw new IllegalArgumentException("The main object has no parent or fk");
                }
            } else if ("CHILD".equals(entry.role())) {
                requireText(entry.parent());
                requireText(entry.fk());
            } else {
                throw new IllegalArgumentException("An object role is MAIN or CHILD");
            }
            checkParts(entry, keys);
        }
        if (mains != 1) {
            throw new IllegalArgumentException("The manifest needs exactly one MAIN object");
        }
        for (ManifestData.ObjectEntry entry : d.objects()) {
            if ("CHILD".equals(entry.role()) && !names.contains(entry.parent())) {
                throw new IllegalArgumentException("A child names a parent that is not in the manifest");
            }
        }
    }

    private static void checkParts(ManifestData.ObjectEntry entry, Set<String> keys) {
        List<PartInfo> parts = entry.parts();
        String folderStart = "data/" + ObjectFolderName.of(entry.name()) + "/";
        for (int i = 0; i < parts.size(); i++) {
            PartInfo part = parts.get(i);
            if (!part.dataRelativeKey().startsWith(folderStart) || !part.sidecarRelativeKey().startsWith(folderStart)) {
                throw new IllegalArgumentException("A part of an object is not in the folder of the object (" + folderStart
                        + ")");
            }
            if (part.partNo() != i + 1) {
                throw new IllegalArgumentException("The part numbers of an object must be 1, 2, 3 ... without gaps");
            }
            if (!keys.add(part.dataRelativeKey()) || !keys.add(part.sidecarRelativeKey())) {
                throw new IllegalArgumentException("Two files of the manifest have the same key");
            }
            if (part.records() < 1) {
                throw new IllegalArgumentException("A part has at least one record");
            }
        }
    }

    private static void requireText(String text) {
        if (text == null) {
            throw new IllegalArgumentException("The manifest has a missing value");
        }
        if (text.isBlank()) {
            throw new IllegalArgumentException("The manifest has an empty value");
        }
        if (text.contains("://") || SECRET_LIKE.matcher(text).find()) {
            throw new IllegalArgumentException("A manifest value looks like a connection string or a credential");
        }
    }
}
