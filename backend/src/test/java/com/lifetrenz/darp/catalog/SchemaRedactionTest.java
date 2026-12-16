package com.lifetrenz.darp.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What is read out of PostgreSQL index text for the /schema response. */
class SchemaRedactionTest {

    private static final String ON = "CREATE INDEX ix ON public.t USING btree ";

    @SuppressWarnings("unchecked")
    private static Map<String, Object> index(String text) {
        Map<String, Object> out = SchemaRedaction.redact(Map.of("kind", "POSTGRESQL", "indexes",
                List.of(Map.of("name", "ix", "definition", text))));
        return ((List<Map<String, Object>>) out.get("indexes")).get(0);
    }

    private static Object columns(String text) {
        return index(text).get("columns");
    }

    @Test
    void givesUniquenessMethodAndColumns() {
        assertThat(index("CREATE UNIQUE INDEX t_pkey ON public.t USING btree (id)")).isEqualTo(Map.of(
                "name", "ix", "partial", false, "unique", true, "method", "btree", "columns", List.of("id")));
        assertThat(index("CREATE INDEX \"odd USING (x)\" ON ONLY public.\"My Table\" USING gin (tags)"))
                .containsEntry("unique", false).containsEntry("method", "gin").containsEntry("columns", List.of("tags"));
    }

    @Test
    void readsPartialFromTheWhereClauseOnlyAndLeavesOutTheRest() {
        assertThat(index(ON + "(id) INCLUDE (name) WITH (fillfactor='70') WHERE (id > 4111)"))
                .containsEntry("partial", true).containsEntry("columns", List.of("id"));
        assertThat(index(ON + "(\"a WHERE b\") WITH (note=' WHERE ')"))
                .containsEntry("partial", false).containsEntry("columns", List.of("\"a WHERE b\""));
    }

    @Test
    void replacesAKeyElementThatHoldsALiteral() {
        assertThat(columns(ON + "(id, ((payload ->> 'SECRET'::text)))")).isEqualTo(List.of("id", "(expression)"));
        assertThat(columns(ON + "(COALESCE(note, 'a), SECRET''s'::text), id)")).isEqualTo(List.of("(expression)", "id"));
        assertThat(columns(ON + "(((amount * 4111)), id)")).isEqualTo(List.of("(expression)", "id"));
        assertThat(columns(ON + "(lower((name)::text), address_2, \"Col 9's\")"))
                .isEqualTo(List.of("lower((name)::text)", "address_2", "\"Col 9's\""));
    }

    @Test
    void givesNothingButTheNameFromTextItCannotRead() {
        Map<String, Object> nameOnly = Map.of("name", "ix", "partial", false);

        assertThat(index(ON + "(lower('SECRET")).isEqualTo(nameOnly);
        assertThat(index(ON + "(replace(name, E'\\', SECRET, '::text, ''))")).isEqualTo(nameOnly);
        assertThat(index("SECRET")).isEqualTo(nameOnly);
    }
}
