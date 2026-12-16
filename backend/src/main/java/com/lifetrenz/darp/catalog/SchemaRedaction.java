package com.lifetrenz.darp.catalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the /schema response may show of a stored definition and its statistics. This is an allow-list: a key that
 * is not named here is not returned. Column defaults, generated expressions, index predicates and partial filters
 * can hold data values. PostgreSQL index text is never returned; method and key columns are read from it, and a
 * key element that holds a literal becomes "(expression)". The stored and fingerprinted definition is not touched.
 */
final class SchemaRedaction {

    private static final String[] TOP = {"kind", "schema", "database", "name", "primaryKey"};
    private static final String[] COLUMN = {"name", "type", "udt", "nullable"};
    private static final String[] FOREIGN_KEY = {"name", "columns", "refSchema", "refTable", "refColumns"};
    private static final String[] PATH = {"path", "types"};
    private static final String[] MONGO_INDEX = {"name", "unique", "sparse", "expireAfterSeconds"};
    private static final String[] KEY_PART = {"field", "direction"};
    private static final String[] STATS = {"rowEstimate", "sampledDocuments", "sampleLimit", "sampleOrder", "presencePercent"};

    private static final String EXPRESSION = "(expression)";
    private static final String NAME = "(?:\"[^\"]*+(?:\"\"[^\"]*+)*+\"|[^\\s.\"]++)";
    /** Everything up to the opening parenthesis of the key list, as pg_get_indexdef writes it. */
    private static final Pattern INDEX_HEAD = Pattern.compile(
            "^CREATE (UNIQUE )?INDEX " + NAME + " ON (?:ONLY )?(?:" + NAME + "\\.)?" + NAME + " USING (\\w+) \\(");
    /** A quoted name, a word, a quote or a digit: enough to find a literal outside names. */
    private static final Pattern WORD_OR_MARK = Pattern.compile(
            "\"[^\"]*+(?:\"\"[^\"]*+)*+\"|[\\p{L}_][\\p{L}\\p{M}\\p{N}_$]*+|'|\\p{N}");
    private static final Pattern QUOTED = Pattern.compile("'[^']*+'|\"[^\"]*+\"");
    private static final Pattern WHERE = Pattern.compile("\\sWHERE\\s");

    private SchemaRedaction() {
    }

    static Map<String, Object> redact(Map<String, Object> definition) {
        boolean mongo = "MONGODB".equals(definition.get("kind"));
        Map<String, Object> out = only(definition, TOP);
        put(out, definition, "columns", c -> only(c, COLUMN));
        put(out, definition, "foreignKeys", f -> only(f, FOREIGN_KEY));
        put(out, definition, "paths", p -> only(p, PATH));
        put(out, definition, "indexes", mongo ? SchemaRedaction::mongoIndex : SchemaRedaction::sqlIndex);
        return out;
    }

    static Map<String, Object> redactStats(Map<String, Object> stats) {
        return only(stats, STATS);
    }

    private static Map<String, Object> only(Map<String, Object> from, String[] keys) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : keys) {
            if (from.containsKey(key)) {
                out.put(key, from.get(key));
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void put(Map<String, Object> out, Map<String, Object> definition, String key,
                            Function<Map<String, Object>, Map<String, Object>> entry) {
        if (definition.get(key) instanceof List<?> entries) {
            out.put(key, ((List<Map<String, Object>>) entries).stream().map(entry).toList());
        }
    }

    private static Map<String, Object> mongoIndex(Map<String, Object> index) {
        Map<String, Object> out = only(index, MONGO_INDEX);
        put(out, index, "key", k -> only(k, KEY_PART));
        out.put("partial", index.get("partialFilter") != null);
        return out;
    }

    /** Name and partial always; uniqueness, method and columns only when the key list can be read with certainty. */
    private static Map<String, Object> sqlIndex(Map<String, Object> index) {
        Map<String, Object> out = only(index, new String[] {"name"});
        out.put("partial", false);
        if (!(index.get("definition") instanceof String definition)) {
            return out;
        }
        Matcher head = INDEX_HEAD.matcher(definition);
        if (!head.find()) {
            return out;
        }
        List<String> columns = new ArrayList<>();
        int end = keyList(definition, head.end(), columns);
        if (end < 0) {
            return out;
        }
        // after the key list come INCLUDE, WITH, TABLESPACE and last WHERE; only the last one is reported
        out.put("partial", WHERE.matcher(QUOTED.matcher(definition.substring(end)).replaceAll("\"\"")).find());
        out.put("unique", head.group(1) != null);
        out.put("method", head.group(2));
        out.put("columns", columns);
        return out;
    }

    /** Fills the key elements that start at {@code from}; returns the position after the list, or -1. */
    private static int keyList(String definition, int from, List<String> columns) {
        int start = from;
        int depth = 0;
        char quote = 0;
        for (int i = from; i < definition.length(); i++) {
            char c = definition.charAt(i);
            if (c == '\\') {
                return -1; // escape strings are not parsed
            }
            if (quote != 0) {
                quote = c == quote ? 0 : quote; // a doubled quote reopens on the next character
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')' && depth > 0) {
                depth--;
            } else if (depth == 0 && (c == ',' || c == ')')) {
                String element = definition.substring(start, i).strip();
                columns.add(hasLiteral(element) ? EXPRESSION : element);
                if (c == ')') {
                    return i + 1;
                }
                start = i + 1;
            }
        }
        return -1;
    }

    private static boolean hasLiteral(String element) {
        return WORD_OR_MARK.matcher(element).results()
                .anyMatch(t -> "'".equals(t.group()) || Character.isDigit(t.group().codePointAt(0))
                        || Character.getType(t.group().codePointAt(0)) == Character.OTHER_NUMBER);
    }
}
