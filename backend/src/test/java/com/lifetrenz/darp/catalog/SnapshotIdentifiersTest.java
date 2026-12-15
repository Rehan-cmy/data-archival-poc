package com.lifetrenz.darp.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** "Identifiers only from snapshots": request input can never become a table or column name. */
class SnapshotIdentifiersTest {

    private static Map<String, Object> col(String name) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("type", "bigint");
        return m;
    }

    private static SnapshotIdentifiers snapshot(String schema, String table, List<String> pk, String... columns) {
        Map<String, Object> def = new LinkedHashMap<>();
        def.put("kind", "POSTGRESQL");
        def.put("schema", schema);
        def.put("name", table);
        def.put("columns", java.util.Arrays.stream(columns).map(SnapshotIdentifiersTest::col).toList());
        def.put("primaryKey", pk);
        return new SnapshotIdentifiers(def);
    }

    @Test
    void tableAndColumnsAreDoubleQuotedFromTheSnapshot() {
        SnapshotIdentifiers ids = snapshot("public", "activity_audit", List.of("id"), "id", "created_date");

        assertThat(ids.table()).isEqualTo("\"public\".\"activity_audit\"");
        assertThat(ids.column("created_date")).isEqualTo("\"created_date\"");
        assertThat(ids.key()).isEqualTo("\"id\"");
    }

    @Test
    void aRequestedNameThatIsNotInTheSnapshotIsRejectedWhateverItLooksLike() {
        SnapshotIdentifiers ids = snapshot("public", "activity_audit", List.of("id"), "id", "created_date");

        for (String hostile : new String[] {"nope", "id\"; DROP TABLE activity_audit; --", "id OR 1=1", "ID", " id", "", null}) {
            assertThatThrownBy(() -> ids.column(hostile)).as(String.valueOf(hostile))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void anEmbeddedQuoteInASnapshotNameIsDoubledSoItCannotCloseTheIdentifier() {
        SnapshotIdentifiers ids = snapshot("public", "we\"ird", List.of("id"), "id", "a\"b");

        assertThat(ids.table()).isEqualTo("\"public\".\"we\"\"ird\"");
        assertThat(ids.column("a\"b")).isEqualTo("\"a\"\"b\"");
    }

    @Test
    void keyNeedsExactlyOnePrimaryKeyColumn() {
        assertThatThrownBy(() -> snapshot("public", "t", List.of("a", "b"), "a", "b").key())
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> snapshot("public", "t", List.of(), "a").key()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aMongoSnapshotIsNotAcceptedForSql() {
        assertThatThrownBy(() -> new SnapshotIdentifiers(Map.of("kind", "MONGODB")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
