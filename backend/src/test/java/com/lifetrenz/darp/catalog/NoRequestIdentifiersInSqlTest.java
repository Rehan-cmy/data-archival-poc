package com.lifetrenz.darp.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * A source-text check of the T05 standard "identifiers only from snapshots". It is a text scan, not a parser.
 *
 * <p>What it covers, in the main sources of the catalog package only (src/main/java/.../catalog):
 * <ul>
 *   <li>The first argument of {@code prepareStatement(}, {@code createStatement(}, {@code .sql(},
 *       {@code executeQuery(} and {@code executeUpdate(} must be made only of string literals and the two fixed
 *       constants {@code TABLE_KINDS} and {@code OBJECT_SELECT}, joined with {@code +}. A variable, a method call or
 *       any other operand is a violation, including a bare {@code prepareStatement(sql)}.</li>
 *   <li>The two fixed constants must themselves be declared as literals only.</li>
 *   <li>Anywhere in those files (comments and string contents ignored): {@code String.format(},
 *       {@code .formatted(}, {@code String.join(}, {@code .concat(}, {@code StringBuilder}, {@code StringBuffer},
 *       {@code MessageFormat} and {@code new Formatter}. The scan cannot tell whether such a builder feeds SQL, so
 *       any use in the package is a violation; a legitimate non-SQL use would need this test changed on purpose.</li>
 * </ul>
 *
 * <p>What it cannot see: SQL built in other packages (registry, org, web); SQL reaching a call through another
 * method or a field that the listed calls do not take directly; a query run through a call not in the list above;
 * SQL read from a resource file; MongoDB filters and commands; and anything done by reflection. It is a guard
 * against the usual mistakes, not a proof.
 */
class NoRequestIdentifiersInSqlTest {

    private static final Path CATALOG_MAIN = Path.of("src/main/java/com/lifetrenz/darp/catalog");
    private static final Set<String> FIXED_CONSTANTS = Set.of("TABLE_KINDS", "OBJECT_SELECT");
    private static final Pattern SQL_CALL = Pattern.compile("(prepareStatement|createStatement|\\.sql|executeQuery|executeUpdate)\\s*\\(");
    private static final List<String> FORBIDDEN = List.of("String.format(", ".formatted(", "String.join(", ".concat(",
            "StringBuilder", "StringBuffer", "MessageFormat", "new Formatter");

    @Test
    void sqlTextOfTheCatalogPackageIsOnlyLiteralsAndTheFixedConstants() throws IOException {
        List<String> violations = new ArrayList<>();
        int files = 0;
        try (Stream<Path> paths = Files.walk(CATALOG_MAIN)) {
            for (Path file : paths.filter(f -> f.toString().endsWith(".java")).toList()) {
                files++;
                violations.addAll(violations(file.getFileName().toString(), Files.readString(file)));
            }
        }
        assertThat(files).as("the scan sees the catalog sources").isGreaterThanOrEqualTo(10);
        assertThat(violations).isEmpty();
    }

    @Test
    void theScanSeesTheRealSqlCallsOfTheCatalogPackage() throws IOException {
        int calls = 0;
        try (Stream<Path> paths = Files.walk(CATALOG_MAIN)) {
            for (Path file : paths.filter(f -> f.toString().endsWith(".java")).toList()) {
                calls += (int) SQL_CALL.matcher(strip(Files.readString(file))).results().count();
            }
        }
        assertThat(calls).as("prepareStatement/.sql calls found in main code").isGreaterThanOrEqualTo(20);
    }

    @Test
    void theScanFlagsEachWayOfBuildingSql() {
        assertThat(violations("t", "c.prepareStatement(\"SELECT \" + name + \" FROM t\");")).isNotEmpty();
        assertThat(violations("t", "c.prepareStatement(sql);")).isNotEmpty();
        assertThat(violations("t", "jdbc.sql(build(x)).update();")).isNotEmpty();
        assertThat(violations("t", "c.prepareStatement(\"SELECT * FROM \" + TABLE_KINDS + x);")).isNotEmpty();
        assertThat(violations("t", "String s = String.format(\"SELECT %s\", name);")).isNotEmpty();
        assertThat(violations("t", "String s = \"SELECT %s\".formatted(name);")).isNotEmpty();
        assertThat(violations("t", "String s = String.join(\",\", cols);")).isNotEmpty();
        assertThat(violations("t", "StringBuilder b = new StringBuilder();")).isNotEmpty();
        assertThat(violations("t", "String s = a.concat(b);")).isNotEmpty();
        assertThat(violations("t", "private static final String OBJECT_SELECT = \"SELECT \" + column;")).isNotEmpty();
    }

    @Test
    void theScanAcceptsLiteralsConstantsCommentsAndCharacters() {
        String ok = """
                private static final String TABLE_KINDS = " c.relkind IN ('r', 'p')";
                // String.format(x) in a comment, and "StringBuilder" in a string, are not code
                /* .formatted( */
                c.prepareStatement(\"\"\"
                        SELECT 1 WHERE x = ? AND \"\"\" + TABLE_KINDS + " ORDER BY c.relname");
                jdbc.sql(OBJECT_SELECT + " WHERE o.id = :id").param("id", id);
                char q = '"';
                """;
        assertThat(violations("t", ok)).isEmpty();
    }

    /** Violations found in one source text; empty when it only builds SQL from literals and the fixed constants. */
    static List<String> violations(String name, String source) {
        String code = strip(source);
        List<String> out = new ArrayList<>();
        for (String banned : FORBIDDEN) {
            if (code.contains(banned)) {
                out.add(name + ": uses " + banned);
            }
        }
        for (String constant : FIXED_CONSTANTS) {
            Matcher decl = Pattern.compile("String\\s+" + constant + "\\s*=([^;]*);").matcher(code);
            while (decl.find()) {
                if (!onlyLiterals(decl.group(1))) {
                    out.add(name + ": " + constant + " is not made of literals only");
                }
            }
        }
        Matcher call = SQL_CALL.matcher(code);
        while (call.find()) {
            String argument = firstArgument(code, call.end());
            if (argument == null) {
                continue; // no argument, as in executeQuery()
            }
            for (String operand : argument.split("\\+", -1)) {
                String o = operand.trim();
                if (!o.equals("\"\"") && !FIXED_CONSTANTS.contains(o)) {
                    out.add(name + ": SQL text contains '" + o + "'");
                }
            }
        }
        return out;
    }

    private static boolean onlyLiterals(String expression) {
        for (String operand : expression.split("\\+", -1)) {
            if (!operand.trim().equals("\"\"")) {
                return false;
            }
        }
        return true;
    }

    /** The first top-level argument of a call whose opening parenthesis ends just before {@code from}; null if empty. */
    private static String firstArgument(String code, int from) {
        int depth = 1;
        for (int i = from; i < code.length(); i++) {
            char ch = code.charAt(i);
            if (ch == '(' || ch == '[' || ch == '{') {
                depth++;
            } else if (ch == ')' || ch == ']' || ch == '}') {
                depth--;
                if (depth == 0) {
                    String arg = code.substring(from, i).trim();
                    return arg.isEmpty() ? null : arg;
                }
            } else if (ch == ',' && depth == 1) {
                return code.substring(from, i).trim();
            }
        }
        return code.substring(from).trim();
    }

    /** Source with comments removed, every string/text-block literal replaced by "" and every char literal by ''. */
    static String strip(String s) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            if (s.startsWith("//", i)) {
                while (i < s.length() && s.charAt(i) != '\n') {
                    i++;
                }
            } else if (s.startsWith("/*", i)) {
                int end = s.indexOf("*/", i + 2);
                i = end < 0 ? s.length() : end + 2;
            } else if (s.startsWith("\"\"\"", i)) {
                int j = i + 3;
                while (j < s.length() && !s.startsWith("\"\"\"", j)) {
                    j += s.charAt(j) == '\\' ? 2 : 1;
                }
                out.append("\"\"");
                i = Math.min(j + 3, s.length());
            } else if (s.charAt(i) == '"') {
                int j = i + 1;
                while (j < s.length() && s.charAt(j) != '"') {
                    j += s.charAt(j) == '\\' ? 2 : 1;
                }
                out.append("\"\"");
                i = Math.min(j + 1, s.length());
            } else if (s.charAt(i) == '\'') {
                int j = i + 1;
                while (j < s.length() && s.charAt(j) != '\'') {
                    j += s.charAt(j) == '\\' ? 2 : 1;
                }
                out.append("''");
                i = Math.min(j + 1, s.length());
            } else {
                out.append(s.charAt(i));
                i++;
            }
        }
        return out.toString();
    }
}
